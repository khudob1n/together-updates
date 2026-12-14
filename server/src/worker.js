import { DurableObject } from 'cloudflare:workers'
import { ApiError, createApi, homeWatchRetention, locationAreaRetention, object, pairContentBodyLimit, requireThat } from './api.js'
import { schema } from './schema.js'
import { createTelegramAuth, invitePage, telegramReturnPage, telegramSchema } from './telegram.js'
import { createUCaller } from './ucaller.js'

function json(value, status = 200) {
  return Response.json(value, { status, headers: { 'Cache-Control': 'no-store' } })
}

function html(body, status = 200) {
  return new Response(body, {
    status,
    headers: {
      'Content-Type': 'text/html; charset=utf-8',
      'Cache-Control': 'no-store',
      'Referrer-Policy': 'no-referrer',
      'X-Content-Type-Options': 'nosniff'
    }
  })
}

async function readJson(request, maxBytes = 8192) {
  const reader = request.body?.getReader()
  requireThat(reader, 400, 'invalid_body')
  let length = 0
  const chunks = []
  try {
    for (;;) {
      const { done, value } = await reader.read()
      if (done) break
      length += value.byteLength
      requireThat(length <= maxBytes, 413, 'body_too_large')
      chunks.push(value)
    }
  } finally {
    if (length > maxBytes) await reader.cancel().catch(() => {})
    reader.releaseLock()
  }
  try {
    return object(JSON.parse(Buffer.concat(chunks).toString()))
  } catch {
    throw new ApiError(400, 'invalid_body')
  }
}

function socketPeer(socket) {
  return {
    ...socket.deserializeAttachment(),
    readyState: socket.readyState,
    bufferedAmount: socket.bufferedAmount,
    send: message => socket.send(message),
    close: (code, reason) => socket.close(code, reason),
    terminate: () => socket.close(1013, 'Try again later')
  }
}

export class TogetherPair extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env)
    this.sql = ctx.storage.sql
    this.sql.exec(schema)
    this.sql.exec(telegramSchema)
    this.sql.exec('CREATE TABLE IF NOT EXISTS rate_limits (key TEXT PRIMARY KEY, count INTEGER, expires_at INTEGER)')
    const allowedEmails = new Set((env.ALLOWED_EMAILS ?? '').split(',').map(email => email.trim().toLowerCase()).filter(Boolean))
    this.configured = allowedEmails.size === 2 && Buffer.byteLength(env.OTP_SECRET ?? '') >= 32
    const transaction = operation => ctx.storage.transactionSync(operation)
    this.api = createApi({
      db: {
        run: (query, ...values) => ({ changes: this.sql.exec(query, ...values).rowsWritten }),
        get: (query, ...values) => this.sql.exec(query, ...values).toArray()[0],
        all: (query, ...values) => this.sql.exec(query, ...values).toArray(),
        transaction
      },
      clients: () => ctx.getWebSockets().map(socketPeer),
      limit: (key, max, window) => this.limit(key, max, window),
      startCall: createUCaller(env),
      phoneIdSecret: env.PHONE_ID_SECRET,
      otpSecret: env.OTP_SECRET,
      allowedEmails,
      inviteUrl: 'https://together-api.khudobin-vs1.workers.dev/invite',
      async sendCode(to, code) {
        requireThat(env.EMAIL_FROM && env.BREVO_API_KEY && env.BREVO_API_KEY !== 'pending-configuration',
          503, 'email_unavailable')
        const controller = new AbortController()
        const timeout = setTimeout(() => controller.abort(), 10_000)
        const response = await fetch('https://api.brevo.com/v3/smtp/email', {
          method: 'POST',
          headers: { 'api-key': env.BREVO_API_KEY, 'Content-Type': 'application/json' },
          body: JSON.stringify({
            sender: { email: env.EMAIL_FROM, name: 'Together' },
            to: [{ email: to }],
            subject: 'Код входа в Together',
            textContent: `Ваш код входа в Together: ${code}. Код действует 10 минут.`
          }),
          signal: controller.signal
        }).catch(error => {
          console.warn('Brevo request failed', error.name)
          throw new ApiError(503, 'email_unavailable', 'provider_connection')
        }).finally(() => clearTimeout(timeout))
        if (!response.ok) {
          const error = await response.json().catch(() => null)
          const code = typeof error?.code === 'string' && /^[a-z0-9_]{1,48}$/.test(error.code)
            ? error.code
            : 'unknown'
          console.warn('Brevo delivery rejected', response.status, code)
          const message = typeof error?.message === 'string' ? error.message : ''
          const detail = /\bip address\b|\bip address(es)? (is|are) not\b/i.test(message)
            ? 'ip_restriction'
            : code
          throw new ApiError(503, 'email_unavailable', `provider_http_${response.status}_${detail}`)
        }
        await response.body?.cancel().catch(() => {})
      }
    })
    this.telegram = createTelegramAuth({
      sql: this.sql, transaction, issueSession: this.api.issueSession, env
    })
  }

  limit(key, maximum, window) {
    const now = Date.now()
    const { count } = this.sql.exec(`
      INSERT INTO rate_limits VALUES (?, 1, ?)
      ON CONFLICT(key) DO UPDATE SET
        count = CASE WHEN expires_at <= ? THEN 1 ELSE count + 1 END,
        expires_at = CASE WHEN expires_at <= ? THEN excluded.expires_at ELSE expires_at END
      RETURNING count
    `, key, now + window, now, now).one()
    requireThat(count <= maximum, 429, 'rate_limited')
  }

  async fetch(request) {
    if (!this.configured) return json({ error: 'service_unconfigured' }, 503)
    const url = new URL(request.url)
    const path = url.pathname
    const identity = {
      authorization: request.headers.get('Authorization'),
      chatCursor: request.headers.get('X-Together-Chat-Version'),
      address: request.headers.get('CF-Connecting-IP') ?? 'unknown'
    }
    try {
      if (path === '/v1/pair/chat/attachment') {
        if (request.method === 'PUT') {
          requireThat(request.body, 400, 'invalid_attachment')
          return json(await this.api.uploadAttachment(identity, request.headers.get('X-Together-Attachment'), request.body))
        }
        if (request.method === 'GET') return this.api.downloadAttachment(identity, url.searchParams)
      }
      const native = /^\/v1\/auth\/telegram\/(android|ios|ios-relay)\/(start|complete|prepare)$/.exec(path)
      const prepareOnDevice = native?.[2] === 'prepare' && native[1] !== 'android'
      if (request.method === 'POST' && (path === '/v1/auth/telegram/start' || native?.[2] === 'start' || prepareOnDevice)) {
        this.limit('telegram-start:' + identity.address, 15, 15 * 60_000)
        return json(await this.telegram.start(native?.[1], prepareOnDevice))
      }
      if (request.method === 'POST' && native?.[2] === 'complete') {
        this.limit('telegram-complete:' + identity.address, 15, 15 * 60_000)
        const { poll_token, code } = await readJson(request)
        await this.telegram.complete(poll_token, code, native[1])
        return json(this.telegram.exchange(poll_token))
      }
      if (request.method === 'POST' && path === '/v1/auth/telegram/exchange') {
        const { poll_token } = await readJson(request)
        return json(this.telegram.exchange(poll_token))
      }
      if (request.method === 'POST' && path === '/v1/auth/telegram/register') {
        this.limit('telegram-register:' + identity.address, 15, 15 * 60_000)
        return json(this.telegram.register(await readJson(request)))
      }
      if (request.method === 'GET' && path === '/v1/auth/telegram/callback') {
        // Browser OIDC always carries state. Native iOS completes via the app's
        // poll token instead, so this page must never create a session by itself.
        if (!url.searchParams.get('state') && (url.searchParams.has('code') || url.searchParams.has('error'))) {
          return html(telegramReturnPage)
        }
        try {
          await this.telegram.complete(url.searchParams.get('state'), url.searchParams.get('code'))
          return html('<!doctype html><meta charset="utf-8"><title>Together</title><p>Вход подтверждён. Вернитесь в приложение Together.</p>')
        } catch {
          return html('<!doctype html><meta charset="utf-8"><title>Together</title><p>Вход не выполнен. Вернитесь в приложение Together.</p>', 400)
        }
      }
      if (path === '/v1/ws') {
        requireThat(request.headers.get('Upgrade')?.toLowerCase() === 'websocket', 426, 'upgrade_required')
        const session = this.api.authenticate(identity)
        const pair = this.api.requirePair(session.user_id)
        const [client, server] = Object.values(new WebSocketPair())
        server.serializeAttachment({
          userId: session.user_id,
          pairId: pair.pair_id,
          tokenHash: session.token_hash,
          deviceId: session.device_id
        })
        this.ctx.acceptWebSocket(server)
        this.api.send(socketPeer(server), { type: 'ready', pair_id: pair.pair_id })
        return new Response(null, { status: 101, webSocket: client })
      }
      const handler = this.api.routes.get(request.method + ' ' + path)
      requireThat(handler, 404, 'not_found')
      return json(await handler(identity, () => readJson(request, path === '/v1/pair/content' ? pairContentBodyLimit : undefined)))
    } catch (error) {
      if (error instanceof ApiError) return json({ error: error.message, reason: error.reason }, error.status)
      console.error('Together request failed', error.name)
      return json({ error: 'internal_error' }, 500)
    } finally {
      await this.scheduleExpiry()
    }
  }

  async webSocketMessage(socket, message) {
    if (typeof message !== 'string' || Buffer.byteLength(message) > 8192) {
      socket.close(1009, 'Invalid message size or type')
      return
    }
    this.api.receive(socketPeer(socket), message)
    await this.scheduleExpiry()
  }

  async alarm() {
    this.api.expireLocations()
    this.api.expireSessions()
    this.sql.exec('DELETE FROM rate_limits WHERE expires_at <= ?', Date.now())
    this.sql.exec('DELETE FROM telegram_logins WHERE expires_at <= ?', Date.now())
    await this.scheduleExpiry()
  }

  async scheduleExpiry() {
    // A single alarm serves all expiry events. Read and set it without an interleaving request.
    await this.ctx.blockConcurrencyWhile(async () => {
      const expiries = this.sql.exec(`
        SELECT
          (SELECT MIN(expires_at) FROM latest_locations) AS latest_location,
          (SELECT MIN(COALESCE(last_area_fix, observed_at) + ?) FROM location_activity) AS location_activity,
          (SELECT MIN(confirmed_at + ?) FROM home_watch) AS home_watch,
          (SELECT MIN(expires_at) FROM email_codes) AS email_code,
          (SELECT MIN(expires_at) FROM invites) AS invite,
          (SELECT MIN(expires_at) FROM sessions) AS session,
          (SELECT MIN(expires_at) FROM rate_limits) AS rate_limit,
          (SELECT MIN(expires_at) FROM phone_logins) AS phone_login,
          (SELECT MIN(expires_at) FROM telegram_logins) AS telegram_login,
          (SELECT MIN(expires_at) FROM demo_sessions) AS demo_session
      `, locationAreaRetention, homeWatchRetention).one()
      const expiry = Math.min(...Object.values(expiries).filter(time => time !== null))
      if (Number.isFinite(expiry) && await this.ctx.storage.getAlarm() !== expiry) {
        await this.ctx.storage.setAlarm(expiry)
      }
    })
  }
}

export default {
  fetch(request, env, ctx) {
    const path = new URL(request.url).pathname
    if (path === '/health' && request.method === 'GET') return json({ ok: true })
    if (path === '/invite' && request.method === 'GET') return html(invitePage)
    if (!path.startsWith('/v1/')) return json({ error: 'not_found' }, 404)
    return ctx.exports.TogetherPair.getByName('private-pair-v1').fetch(request)
  }
}

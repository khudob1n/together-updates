import { createHash, createHmac, randomBytes, randomInt, randomUUID, timingSafeEqual } from 'node:crypto'
import { nextTaskDeadline, taskPlan } from './task-planning.js'

export const pairContentBodyLimit = 32 * 1024
const minute = 60_000
const day = 24 * 60 * minute
export const locationAreaRetention = day
export const homeWatchRetention = 12 * 60 * minute
const locationAreaRadius = 150
const locationAreaMaxAccuracy = 100
const inviteCodeLifetime = 10 * minute
const onlineWindow = 45_000
const presenceWriteInterval = 10_000
const attachmentLimit = 20 * 1024 * 1024
const albumLimit = 60 * 1024 * 1024
const albumPhotoLimit = 32
const attachmentBudget = 512 * 1024 * 1024
const attachmentChunk = 512 * 1024
const reactionEmojis = new Set(['❤️', '👍', '😂', '😮', '😢', '🔥'])
const secret = () => randomBytes(32).toString('base64url')
const sixDigitCode = () => String(randomInt(1_000_000)).padStart(6, '0')
const hash = value => createHash('sha256').update(value).digest('hex')
const iso = value => new Date(value).toISOString()
const locationFields = ({ lat, lon, accuracy_m, captured_at, received_at, expires_at, area_since, home_since, home_monitored, speed_mps, battery_percent }) => ({
  lat, lon, accuracy_m, captured_at: iso(captured_at), received_at: iso(received_at), expires_at: iso(expires_at),
  ...(area_since != null && accuracy_m <= locationAreaMaxAccuracy ? { area_since: iso(area_since) } : {}),
  ...(home_since != null ? { home_since: iso(home_since) } : {}),
  ...(home_since != null && home_monitored ? { home_monitored: true } : {}),
  ...(speed_mps != null ? { speed_mps } : {}),
  ...(battery_percent != null ? { battery_percent } : {}),
})

function distanceMeters(lat1, lon1, lat2, lon2) {
  const radians = Math.PI / 180
  const a = Math.sin((lat2 - lat1) * radians / 2) ** 2 +
    Math.cos(lat1 * radians) * Math.cos(lat2 * radians) * Math.sin((lon2 - lon1) * radians / 2) ** 2
  return 12_742_000 * Math.asin(Math.sqrt(Math.min(1, a)))
}

function activityFor(point, previous, area, measuredSpeed, battery, preferences, watch) {
  const { lat, lon, accuracy_m, captured_at } = point
  const accurate = accuracy_m <= locationAreaMaxAccuracy
  const sameArea = area?.last_area_fix != null && captured_at - area.last_area_fix <= locationAreaRetention
  let anchorLat = sameArea ? area.anchor_lat : null
  let anchorLon = sameArea ? area.anchor_lon : null
  let since = sameArea ? area.area_since : null
  let lastFix = sameArea ? area.last_area_fix : null
  if (accurate) {
    const threshold = locationAreaRadius + Math.min(accuracy_m, 40)
    if (anchorLat == null || distanceMeters(anchorLat, anchorLon, lat, lon) > threshold) {
      anchorLat = lat
      anchorLon = lon
      since = captured_at
    }
    lastFix = captured_at
  }
  let speed = measuredSpeed ?? null
  if (speed == null && accurate && previous?.accuracy_m <= locationAreaMaxAccuracy) {
    const seconds = (captured_at - previous.captured_at) / 1000
    if (seconds >= 2 && seconds <= 120) {
      const distance = distanceMeters(previous.lat, previous.lon, lat, lon)
      const estimate = distance / seconds
      if (distance > Math.max(12, previous.accuracy_m + accuracy_m) && estimate <= 150) speed = estimate
    }
  }
  // A sleeping phone may go quiet. Only the same uninterrupted monitor can confirm a stay
  // across expiry, and only after another accurate observation inside the home zone.
  const atHome = preferences?.home_lat != null && accurate && (speed ?? 0) < 0.8 &&
    distanceMeters(preferences.home_lat, preferences.home_lon, lat, lon) <= locationAreaRadius
  const continuous = watch && captured_at - watch.confirmed_at < homeWatchRetention
  const prior = previous?.expires_at > point.received_at ? preferences?.home_since : null
  const homeSince = atHome ? prior ?? (continuous ? watch.since : captured_at) : null
  // Existing clients consented only to a low-battery warning.
  const showBattery = preferences?.share_battery == null ? battery <= 20 : preferences.share_battery === 1
  return { anchor_lat: anchorLat, anchor_lon: anchorLon, area_since: since, last_area_fix: lastFix,
    observed_at: captured_at, speed_mps: speed, home_since: homeSince,
    battery_percent: battery != null && showBattery ? battery : null }
}

export class ApiError extends Error {
  constructor(status, code, reason) {
    super(code)
    this.status = status
    this.reason = reason
  }
}

export function requireThat(condition, status, code) {
  if (!condition) throw new ApiError(status, code)
}

export function object(value) {
  requireThat(value && typeof value === 'object' && !Array.isArray(value), 400, 'invalid_body')
  return value
}

function shortText(value, max) {
  requireThat(typeof value === 'string' && value.trim().length > 0 && value.length <= max, 400, 'invalid_text')
  return value.trim()
}

function chatRequest(value) {
  const { kind, note = '' } = object(value)
  requireThat(typeof note === 'string' && note.length <= 240, 400, 'invalid_chat_request')
  if (kind === 'money') {
    const { amount_minor, currency } = value
    requireThat(Number.isSafeInteger(amount_minor) && amount_minor > 0 && amount_minor <= 99_999_999_999 &&
      ['RUB', 'EUR', 'USD'].includes(currency), 400, 'invalid_chat_request')
    return { kind, amount_minor, currency, note: note.trim() }
  }
  requireThat(kind === 'pickup', 400, 'invalid_chat_request')
  const { address = '', latitude = null, longitude = null } = value
  const coordinates = Number.isFinite(latitude) && Math.abs(latitude) <= 90 &&
    Number.isFinite(longitude) && Math.abs(longitude) <= 180
  requireThat(typeof address === 'string' && address.length <= 180 &&
    (coordinates || (latitude === null && longitude === null && address.trim())),
  400, 'invalid_chat_request')
  return { kind, address: address.trim(), latitude, longitude, note: note.trim() }
}

function chatRequestText(request) {
  const heading = request.kind === 'pickup'
    ? 'забери меня · ' + (request.address || `${request.latitude}, ${request.longitude}`)
    : `запрос денег · ${(request.amount_minor / 100).toFixed(2).replace('.', ',')} ${request.currency}`
  return request.note ? `${heading}\n${request.note}` : heading
}

function attachmentBody(body) {
  const input = body[Symbol.asyncIterator]()
  let pending = new Uint8Array(0)
  return {
    async read(size) {
      const chunks = []
      for (let remaining = size; remaining > 0;) {
        const chunk = new Uint8Array(Math.min(attachmentChunk, remaining))
        for (let offset = 0; offset < chunk.length;) {
          if (!pending.length) {
            const next = await input.next()
            requireThat(!next.done, 400, 'invalid_attachment')
            pending = next.value
          }
          const count = Math.min(pending.length, chunk.length - offset)
          chunk.set(pending.subarray(0, count), offset)
          pending = pending.subarray(count)
          offset += count
        }
        chunks.push(chunk)
        remaining -= chunk.length
      }
      return chunks
    },
    async finish() {
      requireThat(!pending.length, 413, 'file_too_large')
      for (let next = await input.next(); !next.done; next = await input.next()) {
        requireThat(!next.value.byteLength, 413, 'file_too_large')
      }
    },
    async close() {
      await input.return?.()
    }
  }
}

function attachmentMetadata(kind, rawName, mime, size) {
  const name = shortText(rawName, 160)
  requireThat(Number.isSafeInteger(size) && size > 0 && size <= attachmentLimit, 413, 'file_too_large')
  requireThat(name !== '.' && name !== '..' && !/[\/\\\u0000-\u001f]/u.test(name) &&
    typeof mime === 'string' && /^[a-z0-9][a-z0-9.+-]{0,62}\/[a-z0-9][a-z0-9.+_-]{0,126}$/.test(mime) &&
    (kind === 'document' || (kind === 'photo' && mime.startsWith('image/')) ||
      (kind === 'video' && mime.startsWith('video/')) || (kind === 'voice' && mime === 'audio/mp4')),
  400, 'invalid_attachment')
  return { kind, name, mime, size }
}

function albumMetadata(bytes) {
  let files
  try {
    files = JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(bytes))
  } catch {
    throw new ApiError(400, 'invalid_attachment')
  }
  requireThat(Array.isArray(files) && files.length >= 2 && files.length <= albumPhotoLimit, 400, 'invalid_attachment')
  return files.map(value => {
    const file = object(value)
    return attachmentMetadata('photo', file.name, file.mime, file.size)
  })
}

export const registrationLifetime = 15 * 60_000
const genders = new Set(['male', 'female', 'other'])

export function registrationDetails(input) {
  const name = typeof input.name === 'string' ? input.name.trim() : ''
  requireThat(name.length > 0 && name.length <= 100, 400, 'invalid_name')
  requireThat(genders.has(input.gender), 400, 'invalid_gender')
  const birthDate = input.birth_date
  requireThat(typeof birthDate === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(birthDate), 400, 'invalid_birth_date')
  const timestamp = Date.parse(birthDate)
  requireThat(Number.isFinite(timestamp) && new Date(timestamp).toISOString().slice(0, 10) === birthDate &&
    birthDate >= '1900-01-01' && birthDate <= new Date().toISOString().slice(0, 10), 400, 'invalid_birth_date')
  return { name, gender: input.gender, birthDate }
}

function isExternalIdentity(email) {
  return /^[a-f0-9]{64}@(?:telegram|phone)\.together\.invalid$/.test(email)
}

function emailAddress(value) {
  const email = shortText(value, 254).toLowerCase()
  requireThat(/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email), 400, 'invalid_email')
  return email
}

export function createApi({
  db, clients, limit, otpSecret, sendCode, allowedEmails, startCall, phoneIdSecret,
  inviteUrl = 'together://invite', locationTtl = 15 * minute, now = Date.now
}) {
  const { run, get, all, transaction } = db
  const routes = new Map()
  const uploading = new Set()
  const route = (method, path, handler) => routes.set(method + ' ' + path, handler)

  function checkEmail(email) {
    requireThat(!isExternalIdentity(email) && !email.endsWith('@demo.together.invalid') && (!allowedEmails || allowedEmails.has(email)), 403, 'email_not_allowed')
    return email
  }

  function authenticate(request) {
    const token = /^Bearer ([A-Za-z0-9_-]{43})$/i.exec(request.authorization ?? '')?.[1]
    requireThat(token, 401, 'unauthorized')
    const session = findSession(hash(token))
    requireThat(session, 401, 'unauthorized')
    return session
  }

  function findSession(tokenHash) {
    const session = get('SELECT s.*, u.email FROM sessions s JOIN users u ON u.id = s.user_id WHERE s.token_hash = ? AND s.expires_at > ?', tokenHash, now())
    if (session && (isExternalIdentity(session.email) || !allowedEmails || allowedEmails.has(session.email))) return session
  }

  function activePair(userId) {
    return get(`
      SELECT mine.pair_id, other.user_id AS partner_id
      FROM pair_members mine JOIN pair_members other ON other.pair_id = mine.pair_id
      WHERE mine.user_id = ? AND mine.left_at IS NULL AND other.left_at IS NULL AND other.user_id <> mine.user_id
    `, userId)
  }

  function requirePair(userId) {
    const pair = activePair(userId)
    requireThat(pair, 409, 'no_active_pair')
    return pair
  }

  function markPresent(pairId, userId) {
    const time = now()
    run(`INSERT INTO pair_presence (pair_id, user_id, last_seen_at) VALUES (?, ?, ?)
      ON CONFLICT(pair_id, user_id) DO UPDATE SET last_seen_at=excluded.last_seen_at
      WHERE pair_presence.last_seen_at <= excluded.last_seen_at - ?`, pairId, userId, time, presenceWriteInterval)
  }

  route('POST', '/v1/pair/presence', request => {
    const { user_id } = authenticate(request)
    const pair = activePair(user_id)
    if (!pair) return { partner: null }
    markPresent(pair.pair_id, user_id)
    const partner = get(`SELECT u.name, u.avatar_url, p.last_seen_at FROM users u LEFT JOIN pair_presence p
      ON p.user_id=u.id AND p.pair_id=? WHERE u.id=?`, pair.pair_id, pair.partner_id)
    const age = partner.last_seen_at == null ? null : Math.max(0, now() - partner.last_seen_at)
    return { partner: {
      name: partner.name,
      avatar_url: partner.avatar_url,
      last_seen_seconds_ago: age == null ? null : Math.floor(age / 1_000),
      online_for_seconds: age == null ? 0 : Math.max(0, Math.ceil((onlineWindow - age) / 1_000)),
    } }
  })

  function send(socket, payload) {
    if (socket.readyState !== 1) return
    if (socket.bufferedAmount > 64 * 1024) {
      socket.terminate()
      return
    }
    socket.send(JSON.stringify(payload))
  }

  function notify(userId, pairId, payload) {
    for (const socket of clients()) {
      if (socket.userId !== userId || socket.pairId !== pairId) continue
      if (!findSession(socket.tokenHash)) {
        socket.close(4001, 'Session expired')
        continue
      }
      if (activePair(userId)?.pair_id === pairId) send(socket, { pair_id: pairId, ...payload })
    }
  }

  function otpDigest(email, code) {
    return createHmac('sha256', otpSecret).update(email + '\n' + code).digest('hex')
  }

  function issueSession(email, deviceName, deviceHint, name = null, avatarUrl) {
    run('INSERT INTO users (id, email, name) VALUES (?, ?, ?) ON CONFLICT(email) DO NOTHING', randomUUID(), email, name)
    if (avatarUrl !== undefined) run('UPDATE users SET avatar_url = ? WHERE email = ?', avatarUrl, email)
    const user = get('SELECT * FROM users WHERE email = ?', email)
    let device = null
    if (deviceHint !== undefined) {
      device = get('SELECT id FROM devices WHERE id = ? AND user_id = ?', shortText(deviceHint, 64), user.id)
    }
    const deviceId = device?.id ?? randomUUID()
    if (device) {
      run('UPDATE devices SET name = ? WHERE id = ?', deviceName, deviceId)
      run('DELETE FROM sessions WHERE device_id = ?', deviceId)
      for (const socket of clients()) {
        if (socket.deviceId === deviceId) socket.close(4001, 'Session replaced')
      }
    } else {
      run('INSERT INTO devices VALUES (?, ?, ?)', deviceId, user.id, deviceName)
    }
    const accessToken = secret()
    const expiry = now() + 30 * 24 * 60 * minute
    run('INSERT INTO sessions VALUES (?, ?, ?, ?)', hash(accessToken), user.id, deviceId, expiry)
    return { user, access_token: accessToken, device_id: deviceId, expires_at: iso(expiry) }
  }

  function phoneToken(value) {
    requireThat(typeof value === 'string' && /^[A-Za-z0-9_-]{43}$/.test(value), 400, 'invalid_login')
    return hash(value)
  }

  route('POST', '/v1/auth/phone/start', async (request, read) => {
    limit('phone-start:' + request.address, 8, 15 * minute)
    const { phone } = await read()
    // Use the canonical international form before both rate limiting and identity lookup.
    requireThat(typeof phone === 'string' && /^\+(?:7\d{10}|(?:373|374|993)\d{8}|(?:375|380|992|994|996|998)\d{9})$/.test(phone) &&
      !/^\+7900000000[12]$/.test(phone), 400, 'invalid_phone')
    requireThat(startCall && Buffer.byteLength(phoneIdSecret ?? '') >= 32, 503, 'phone_unconfigured')
    const email = createHmac('sha256', phoneIdSecret).update(phone).digest('hex') + '@phone.together.invalid'

    // Reserve capacity before yielding to the provider, including for concurrent requests.
    limit('call-minute:' + email, 1, minute)
    limit('call-day:' + email, 5, day)
    limit('calls-hour', 12, 60 * minute)
    limit('calls-day', 40, day)
    const code = await startCall(phone.slice(1))
    const challenge = secret()
    const key = hash(challenge)
    transaction(() => {
      run('DELETE FROM phone_logins WHERE email = ? AND digest IS NOT NULL', email)
      run('INSERT INTO phone_logins (token_hash, email, digest, expires_at) VALUES (?, ?, ?, ?)',
        key, email, otpDigest(key, code), now() + 5 * minute)
    })
    return { challenge, expires_in: 300, resend_after: 60 }
  })

  route('POST', '/v1/auth/phone/verify', async (request, read) => {
    limit('phone-verify:' + request.address, 30, 15 * minute)
    const { challenge, code } = await read()
    const key = phoneToken(challenge)
    requireThat(typeof code === 'string' && /^\d{4}$/.test(code), 400, 'invalid_call_code')
    const entry = get('SELECT * FROM phone_logins WHERE token_hash = ? AND digest IS NOT NULL AND expires_at > ?', key, now())
    requireThat(entry, 400, 'invalid_login')
    // Persist failed attempts outside a transaction that rolls back on errors.
    if (!timingSafeEqual(Buffer.from(entry.digest), Buffer.from(otpDigest(key, code)))) {
      if (entry.attempts >= 4) {
        run('DELETE FROM phone_logins WHERE token_hash = ?', key)
        throw new ApiError(429, 'call_attempts_exhausted')
      }
      run('UPDATE phone_logins SET attempts = attempts + 1 WHERE token_hash = ?', key)
      throw new ApiError(400, 'invalid_call_code')
    }
    return transaction(() => {
      run('DELETE FROM phone_logins WHERE token_hash = ?', key)
      if (get('SELECT 1 FROM users WHERE email = ?', entry.email)) {
        return { state: 'complete', ...issueSession(entry.email, 'Телефон') }
      }
      // Only a new, independent token can authorize registration after a successful call.
      const token = secret()
      run('INSERT INTO phone_logins (token_hash, email, expires_at) VALUES (?, ?, ?)',
        hash(token), entry.email, now() + registrationLifetime)
      return { state: 'registration_required', registration_token: token }
    })
  })

  route('POST', '/v1/auth/phone/register', async (request, read) => {
    limit('phone-register:' + request.address, 15, 15 * minute)
    const input = await read()
    const key = phoneToken(input.registration_token)
    return transaction(() => {
      const entry = get('SELECT email FROM phone_logins WHERE token_hash = ? AND digest IS NULL AND expires_at > ?', key, now())
      requireThat(entry, 400, 'invalid_login')
      const { name, gender, birthDate } = registrationDetails(input)
      run('DELETE FROM phone_logins WHERE email = ? AND digest IS NULL', entry.email)
      const session = issueSession(entry.email, 'Телефон', undefined, name)
      run('INSERT INTO user_registration (user_id, gender, birth_date) VALUES (?, ?, ?)', session.user.id, gender, birthDate)
      return { state: 'complete', ...session }
    })
  })

  route('POST', '/v1/auth/start', async (request, read) => {
    limit('start:' + request.address, 30, 15 * minute)
    const email = checkEmail(emailAddress((await read()).email))
    const time = now()
    const previous = get('SELECT resend_at FROM email_codes WHERE email = ?', email)
    requireThat(!previous || previous.resend_at <= time, 429, 'resend_too_soon')
    const code = sixDigitCode()
    const digest = otpDigest(email, code)
    run('INSERT OR REPLACE INTO email_codes (email, digest, expires_at, resend_at) VALUES (?, ?, ?, ?)',
      email, digest, time + 10 * minute, time + minute)
    try {
      await sendCode(email, code)
    } catch (error) {
      run('DELETE FROM email_codes WHERE email = ? AND digest = ?', email, digest)
      if (error instanceof ApiError) throw error
      throw new ApiError(503, 'email_unavailable')
    }
    return { expires_in: 600, resend_after: 60 }
  })

  route('POST', '/v1/auth/verify', async (request, read) => {
    limit('verify:' + request.address, 100, 15 * minute)
    const input = await read()
    const email = checkEmail(emailAddress(input.email))
    const deviceName = shortText(input.device_name ?? 'Телефон', 100)
    requireThat(typeof input.code === 'string' && /^\d{6}$/.test(input.code), 400, 'invalid_code')
    const entry = get('SELECT * FROM email_codes WHERE email = ?', email)
    requireThat(entry && entry.expires_at > now() && entry.attempts < 5, 401, 'invalid_code')
    if (!timingSafeEqual(Buffer.from(entry.digest), Buffer.from(otpDigest(email, input.code)))) {
      run('UPDATE email_codes SET attempts = attempts + 1 WHERE email = ?', email)
      throw new ApiError(401, 'invalid_code')
    }
    return transaction(() => {
      run('DELETE FROM email_codes WHERE email = ?', email)
      return issueSession(email, deviceName, input.device_id)
    })
  })

  route('GET', '/v1/me', request => {
    const session = authenticate(request)
    return {
      user: get('SELECT * FROM users WHERE id = ?', session.user_id),
      device_id: session.device_id,
      devices: all(`
        SELECT d.id, d.name, EXISTS (
          SELECT 1 FROM sessions s WHERE s.device_id = d.id AND s.expires_at > ?
        ) AS signed_in FROM devices d WHERE d.user_id = ? ORDER BY d.name, d.id
      `, now(), session.user_id).map(device => ({ ...device, signed_in: Boolean(device.signed_in) }))
    }
  })

  route('PATCH', '/v1/me', async (request, read) => {
    const input = await read()
    const { user_id } = authenticate(request)
    const user = get('SELECT * FROM users WHERE id = ?', user_id)
    if (Object.hasOwn(input, 'name')) user.name = shortText(input.name, 100)
    if (Object.hasOwn(input, 'avatar_url')) {
      const avatar = input.avatar_url === null ? null : shortText(input.avatar_url, 2048)
      requireThat(avatar === null || URL.parse(avatar)?.protocol === 'https:', 400, 'invalid_avatar_url')
      user.avatar_url = avatar
    }
    run('UPDATE users SET name = ?, avatar_url = ? WHERE id = ?', user.name, user.avatar_url, user_id)
    return { user }
  })

  route('DELETE', '/v1/me/sessions', async (request, read) => {
    const deviceId = shortText((await read()).device_id, 64)
    const { user_id } = authenticate(request)
    requireThat(get('SELECT 1 FROM devices WHERE id = ? AND user_id = ?', deviceId, user_id), 404, 'device_not_found')
    run('DELETE FROM sessions WHERE device_id = ?', deviceId)
    for (const socket of clients()) {
      if (socket.deviceId === deviceId) socket.close(4001, 'Session revoked')
    }
    return { revoked: true }
  })

  function inviteCodeDigest(code) {
    return createHmac('sha256', otpSecret).update('pair-invite\n' + code).digest('hex')
  }

  route('POST', '/v1/pair/invites', request => {
    const { user_id } = authenticate(request)
    const token = secret()
    const tokenHash = hash(token)
    const time = now()
    const expires = time + day
    const codeExpires = time + inviteCodeLifetime
    const code = transaction(() => {
      requireThat(!activePair(user_id), 409, 'already_paired')
      run('DELETE FROM invite_codes WHERE expires_at <= ?', time)
      for (let attempt = 0; attempt < 16; attempt++) {
        const code = sixDigitCode()
        const digest = inviteCodeDigest(code)
        if (get('SELECT 1 FROM invite_codes WHERE digest = ?', digest)) continue
        run('DELETE FROM invites WHERE user_id = ?', user_id)
        run('INSERT INTO invites VALUES (?, ?, ?)', tokenHash, user_id, expires)
        run('INSERT INTO invite_codes VALUES (?, ?, ?)', digest, tokenHash, codeExpires)
        return code
      }
      throw new ApiError(503, 'invite_unavailable')
    })
    const link = new URL(inviteUrl)
    if (link.protocol === 'https:') link.hash = token
    else link.searchParams.set('token', token)
    return { url: link.href, token, expires_at: iso(expires), code, code_expires_at: iso(codeExpires) }
  })

  route('DELETE', '/v1/pair/invites', request => {
    run('DELETE FROM invites WHERE user_id = ?', authenticate(request).user_id)
    return { cancelled: true }
  })

  // The caller owns the transaction so a demo identity and its membership are created together.
  function acceptInvite(userId, tokenHash) {
    const invite = get('SELECT * FROM invites WHERE token_hash = ? AND expires_at > ?', tokenHash, now())
    requireThat(invite, 404, 'invite_unavailable')
    requireThat(userId !== invite.user_id, 409, 'own_invite')
    requireThat(!activePair(userId) && !activePair(invite.user_id), 409, 'already_paired')
    const pairId = randomUUID()
    run('INSERT INTO pairs (id, created_at) VALUES (?, ?)', pairId, now())
    run('INSERT INTO pair_members (pair_id, user_id) VALUES (?, ?), (?, ?)', pairId, userId, pairId, invite.user_id)
    run('DELETE FROM invites WHERE user_id IN (?, ?)', userId, invite.user_id)
    return pairId
  }

  route('POST', '/v1/pair/invites/accept', async (request, read) => {
    const input = await read()
    const { user_id } = authenticate(request)
    if (input.code === undefined) {
      const token = shortText(input.token, 64)
      return transaction(() => ({ pair_id: acceptInvite(user_id, hash(token)) }))
    }

    requireThat(typeof input.code === 'string' && /^[0-9]{6}$/.test(input.code), 400, 'invalid_invite')
    limit('invite-code:user:' + user_id, 5, inviteCodeLifetime)
    limit('invite-code:address:' + request.address, 30, inviteCodeLifetime)
    limit('invite-code:all', 200, inviteCodeLifetime)
    return transaction(() => {
      const code = get('SELECT token_hash FROM invite_codes WHERE digest = ? AND expires_at > ?',
        inviteCodeDigest(input.code), now())
      requireThat(code, 404, 'invite_unavailable')
      return { pair_id: acceptInvite(user_id, code.token_hash) }
    })
  })

  function endPair(pairId) {
    transaction(() => {
      const time = now()
      run('DELETE FROM pair_entries WHERE pair_id = ?', pairId)
      run('DELETE FROM pair_presence WHERE pair_id = ?', pairId)
      run('DELETE FROM chat_read_receipts WHERE pair_id = ?', pairId)
      run('DELETE FROM latest_locations WHERE pair_id = ?', pairId)
      run('DELETE FROM location_settings WHERE pair_id = ?', pairId)
      run('DELETE FROM map_preferences WHERE pair_id = ?', pairId)
      const demo = get('SELECT user_id FROM demo_sessions WHERE pair_id = ?', pairId)
      if (demo) {
        run('DELETE FROM demo_sessions WHERE pair_id = ?', pairId)
        run('DELETE FROM pair_members WHERE pair_id = ?', pairId)
        run('DELETE FROM pairs WHERE id = ?', pairId)
        run('DELETE FROM users WHERE id = ?', demo.user_id)
      } else {
        run('UPDATE pairs SET ended_at = ? WHERE id = ?', time, pairId)
        run('UPDATE pair_members SET left_at = ? WHERE pair_id = ?', time, pairId)
      }
    })
    for (const socket of clients()) {
      if (socket.pairId !== pairId) continue
      if (findSession(socket.tokenHash)) send(socket, { type: 'pair.ended', pair_id: pairId })
      socket.close(4003, 'Pair ended')
    }
    return { ended: true }
  }

  route('DELETE', '/v1/pair/membership', request => {
    const pair = activePair(authenticate(request).user_id)
    return pair ? endPair(pair.pair_id) : { ended: true }
  })

  function demoKey(request) {
    const match = /^Bearer ([A-Za-z0-9_-]{43})$/.exec(request.authorization ?? '')
    requireThat(match, 401, 'unauthorized')
    return hash(match[1])
  }

  function demoSession(request) {
    const demo = get('SELECT * FROM demo_sessions WHERE token_hash = ? AND expires_at > ?', demoKey(request), now())
    requireThat(demo, 401, 'demo_ended')
    return demo
  }

  function contentState(pairId, userId, chatCursor) {
    const content = {
      pair_id: pairId, messages: [], tasks: [], folders: [], pickup_trips: {}, message_actions: true, chat_requests: true,
      task_quick_actions: true, task_planning: true,
      read_through: 0, partner_read_through: 0
    }
    if (!pairId) return content
    const taskNames = new Map(all(`SELECT u.id, u.name FROM pair_members m JOIN users u ON u.id = m.user_id
      WHERE m.pair_id = ? AND m.left_at IS NULL`, pairId).map(user => [user.id, user.name]))
    for (const receipt of all('SELECT user_id, through_id FROM chat_read_receipts WHERE pair_id = ?', pairId)) {
      if (receipt.user_id === userId) content.read_through = receipt.through_id
      else content.partner_read_through = receipt.through_id
    }
    const folders = new Map()
    const reactions = new Map()
    const albumPhotos = new Map()
    const checklists = new Map()
    for (const item of all(`
      SELECT c.entry_id, c.item_id, c.text, c.done FROM task_checklist c JOIN pair_entries e ON e.id=c.entry_id
      WHERE e.pair_id=? AND e.deleted=0 ORDER BY c.entry_id, c.position`, pairId)) {
      if (!checklists.has(item.entry_id)) checklists.set(item.entry_id, [])
      checklists.get(item.entry_id).push({ id: item.item_id, text: item.text, done: Boolean(item.done) })
    }
    for (const row of all(`
      SELECT r.entry_id, r.emoji, COUNT(*) AS count, MAX(r.user_id = ?) AS mine
      FROM chat_reactions r JOIN pair_entries e ON e.id = r.entry_id
      WHERE e.pair_id = ? GROUP BY r.entry_id, r.emoji ORDER BY r.emoji`, userId, pairId)) {
      if (!reactions.has(row.entry_id)) reactions.set(row.entry_id, [])
      reactions.get(row.entry_id).push({ emoji: row.emoji, count: row.count, mine: Boolean(row.mine) })
    }
    for (const { entry_id, ...photo } of all(`
      SELECT p.entry_id, 'photo' AS kind, p.name, p.mime, p.size
      FROM chat_album_photos p JOIN pair_entries e ON e.id = p.entry_id
      WHERE e.pair_id = ? AND e.deleted = 0 ORDER BY p.entry_id, p.position`, pairId)) {
      if (!albumPhotos.has(entry_id)) albumPhotos.set(entry_id, [])
      albumPhotos.get(entry_id).push(photo)
    }
    const rows = all(`SELECT e.*, a.kind AS attachment_kind, a.name, a.mime, a.size, t.sent_at_ms,
      d.reply_to, d.edited_at_ms, r.payload AS chat_request, q.created_at_ms, q.note AS task_note, q.due_day, q.due_at_ms,
      q.assignee_id, q.completed_at_ms, q.completed_by, q.revision AS task_revision,
      trip.trip_id, trip.state, trip.eta_ms, trip.updated_at_ms,
      p.repeat_rule, p.remind_rule, p.time_zone, p.remind_at_ms
      FROM pair_entries e LEFT JOIN chat_attachments a ON a.entry_id = e.id
      LEFT JOIN chat_message_times t ON t.entry_id = e.id
      LEFT JOIN chat_message_details d ON d.entry_id = e.id
      LEFT JOIN chat_requests r ON r.entry_id = e.id
      LEFT JOIN pickup_trips trip ON trip.entry_id = e.id
      LEFT JOIN task_details q ON q.entry_id = e.id
      LEFT JOIN task_planning p ON p.entry_id = e.id
      WHERE e.pair_id = ? AND e.deleted = 0 AND NOT EXISTS (
        SELECT 1 FROM chat_message_hidden h WHERE h.entry_id = e.id AND h.user_id = ?
      ) ORDER BY e.id`, pairId, userId)
    for (const row of rows) {
      switch (row.kind) {
        case 'message': {
          const message = { id: row.id, text: row.text || row.name, mine: row.author_id === userId }
          if (row.sent_at_ms != null) message.sent_at_ms = row.sent_at_ms
          if (row.reply_to != null) message.reply_to = row.reply_to
          if (row.edited_at_ms != null) message.edited_at_ms = row.edited_at_ms
          if (row.chat_request != null) message.request = JSON.parse(row.chat_request)
          if (row.trip_id != null) content.pickup_trips[row.id] = pickupStatus(row)
          if (row.attachment_kind) {
            message.caption = row.text
            message.attachment = { kind: row.attachment_kind, name: row.name, mime: row.mime, size: row.size }
            if (albumPhotos.has(row.id)) message.photos = [message.attachment, ...albumPhotos.get(row.id)]
          }
          if (reactions.has(row.id)) message.reactions = reactions.get(row.id)
          content.messages.push(message)
          break
        }
        case 'task':
          content.tasks.push({
            id: row.id, text: row.text, done: Boolean(row.done), note: row.task_note ?? '',
            author: taskNames.get(row.author_id) || (row.author_id === userId ? 'вы' : 'партнёр'),
            created_at_ms: row.created_at_ms, due_day: row.due_day, due_at_ms: row.due_at_ms,
            assignee: row.assignee_id == null ? 'any' : row.assignee_id === userId ? 'me' : 'partner',
            completed_at_ms: row.completed_at_ms,
            completed_by: row.completed_by == null ? null : taskNames.get(row.completed_by) ||
              (row.completed_by === userId ? 'вы' : 'партнёр'),
            revision: row.task_revision ?? 0, checklist: checklists.get(row.id) ?? [],
            ...(row.time_zone ? { planning: { repeat: row.repeat_rule, reminder: row.remind_rule, time_zone: row.time_zone } } : {}),
            ...(!row.done && row.assignee_id === userId && row.remind_at_ms != null ? { remind_at_ms: row.remind_at_ms } : {})
          })
          break
        case 'folder': {
          const folder = { id: row.id, name: row.text, ideas: [] }
          folders.set(row.id, folder)
          content.folders.push(folder)
          break
        }
        case 'idea':
          folders.get(row.folder_id)?.ideas.push(row.text)
          break
      }
    }
    const versionOf = messages => hash(JSON.stringify([pairId, userId, messages]))
    content.chat_version = versionOf(content.messages)
    const cursor = /^([0-9]{1,16}):([a-f0-9]{64})$/.exec(chatCursor ?? '')
    if (cursor && cursor[2] === content.chat_version) {
      delete content.messages
    } else if (cursor) {
      const lastId = Number(cursor[1])
      const prefixSize = lastId === 0 ? 0 : content.messages.findIndex(message => message.id === lastId) + 1
      if ((lastId === 0 || prefixSize > 0) && cursor[2] === versionOf(content.messages.slice(0, prefixSize))) {
        content.messages_append = content.messages.slice(prefixSize)
        content.chat_base_version = cursor[2]
        delete content.messages
      }
    }
    return content
  }

  function visibleMessage(pairId, userId, id) {
    return get(`SELECT e.id, e.author_id, e.text, a.entry_id AS attachment, r.entry_id AS chat_request
      FROM pair_entries e LEFT JOIN chat_attachments a ON a.entry_id = e.id
      LEFT JOIN chat_requests r ON r.entry_id = e.id
      WHERE e.pair_id = ? AND e.id = ? AND e.kind = 'message' AND e.deleted = 0
      AND NOT EXISTS (SELECT 1 FROM chat_message_hidden h WHERE h.entry_id = e.id AND h.user_id = ?)`, pairId, id, userId)
  }

  function validateReply(pairId, userId, replyTo) {
    if (replyTo === null) return
    requireThat(Number.isSafeInteger(replyTo) && replyTo > 0, 400, 'invalid_action')
    requireThat(visibleMessage(pairId, userId, replyTo), 404, 'entry_missing')
  }

  function pickupStatus({ trip_id, state, eta_ms, updated_at_ms }) {
    return { trip_id, state, eta_ms, updated_at_ms }
  }

  route('PUT', '/v1/pair/pickup', async (request, read) => {
    const input = await read()
    const { user_id } = authenticate(request)
    const { pair_id, partner_id } = requirePair(user_id)
    requireThat(input.pair_id === pair_id, 409, 'pair_changed')
    limit('pickup:' + user_id, 60, minute)
    const { id, trip_id, previous_trip_id, sequence, state, remaining_seconds = null } = input
    requireThat(Number.isSafeInteger(id) && id > 0 && typeof trip_id === 'string' &&
      /^[a-f0-9-]{36}$/.test(trip_id) && Number.isSafeInteger(sequence) && sequence > 0 &&
      ['driving', 'arrived', 'cancelled'].includes(state), 400, 'invalid_trip')
    requireThat(remaining_seconds === null || (state === 'driving' && Number.isSafeInteger(remaining_seconds) &&
      remaining_seconds >= 0 && remaining_seconds <= 7 * 86400), 400, 'invalid_trip')
    return transaction(() => {
      const message = visibleMessage(pair_id, user_id, id)
      requireThat(message?.chat_request && message.author_id === partner_id, 404, 'entry_missing')
      const card = get('SELECT payload FROM chat_requests WHERE entry_id=?', id)
      requireThat(JSON.parse(card.payload).kind === 'pickup', 400, 'invalid_trip')
      const current = get('SELECT * FROM pickup_trips WHERE entry_id=?', id)
      if (current?.trip_id === trip_id) {
        if (sequence <= current.sequence) return pickupStatus(current)
        requireThat(current.state === 'driving', 409, 'trip_ended')
      } else {
        requireThat((current?.trip_id ?? null) === previous_trip_id, 409, 'trip_changed')
      }
      const updated = now()
      const eta = remaining_seconds === null ? null : updated + remaining_seconds * 1000
      run(`INSERT INTO pickup_trips (entry_id, trip_id, sequence, state, eta_ms, updated_at_ms)
        VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT(entry_id) DO UPDATE SET
        trip_id=excluded.trip_id, sequence=excluded.sequence, state=excluded.state,
        eta_ms=excluded.eta_ms, updated_at_ms=excluded.updated_at_ms`, id, trip_id, sequence, state, eta, updated)
      return { trip_id, state, eta_ms: eta, updated_at_ms: updated }
    })
  })

  function taskFields(userId, input) {
    const text = shortText(input.text, 500)
    const { note = '', due_day = null, due_at_ms = null, assignee = 'any' } = input
    requireThat(typeof note === 'string' && note.length <= 1000, 400, 'invalid_text')
    if (due_day !== null) {
      requireThat(due_at_ms === null && typeof due_day === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(due_day) &&
        due_day >= '1900-01-01' && due_day <= '2200-12-31', 400, 'invalid_task_due')
      const stamp = Date.parse(due_day)
      requireThat(Number.isFinite(stamp) && iso(stamp).slice(0, 10) === due_day, 400, 'invalid_task_due')
    }
    if (due_at_ms !== null) {
      requireThat(Number.isSafeInteger(due_at_ms) && due_at_ms >= Date.UTC(1899, 0, 1) &&
        due_at_ms < Date.UTC(2202, 0, 1), 400, 'invalid_task_due')
    }
    requireThat(['any', 'me', 'partner'].includes(assignee), 400, 'invalid_task_assignee')
    const assigneeId = assignee === 'any' ? null : assignee === 'me' ? userId : requirePair(userId).partner_id
    return [text, note.trim(), due_day, due_at_ms, assigneeId]
  }

  function readTaskPlan(input, dueDay, dueAt, previous) {
    try { return taskPlan(input.planning, dueDay, dueAt, previous) }
    catch { throw new ApiError(400, 'invalid_task_planning') }
  }

  function readChecklist(input) {
    if (input === undefined) return null
    requireThat(Array.isArray(input) && input.length <= 24, 400, 'invalid_checklist')
    const seen = new Set()
    return input.map(value => {
      const { id, text } = object(value)
      requireThat(typeof id === 'string' && /^[a-zA-Z0-9-]{16,64}$/.test(id) && !seen.has(id), 400, 'invalid_checklist')
      seen.add(id)
      return { id, text: shortText(text, 120) }
    })
  }

  function taskChecklist(id) {
    return all('SELECT item_id AS id, text FROM task_checklist WHERE entry_id=? ORDER BY position', id)
  }

  function saveChecklist(id, items) {
    const retained = new Set(items.map(item => item.id))
    for (const old of taskChecklist(id)) {
      if (!retained.has(old.id)) run('DELETE FROM task_checklist WHERE entry_id=? AND item_id=?', id, old.id)
    }
    items.forEach((item, position) => {
      run(`INSERT INTO task_checklist (entry_id, item_id, position, text) VALUES (?,?,?,?)
        ON CONFLICT(entry_id, item_id) DO UPDATE SET position=excluded.position, text=excluded.text`,
        id, item.id, position, item.text)
    })
  }

  function saveTaskPlan(id, plan, previousEntryId = null, completionRevision = null) {
    run(`INSERT INTO task_planning (entry_id, repeat_rule, remind_rule, time_zone, anchor_day, local_time,
      remind_at_ms, previous_entry_id, previous_completion_revision) VALUES (?,?,?,?,?,?,?,?,?)
      ON CONFLICT(entry_id) DO UPDATE SET repeat_rule=excluded.repeat_rule, remind_rule=excluded.remind_rule,
      time_zone=excluded.time_zone, anchor_day=excluded.anchor_day, local_time=excluded.local_time,
      remind_at_ms=excluded.remind_at_ms`, id, plan?.repeat_rule ?? 'none', plan?.remind_rule ?? 'none',
      plan?.time_zone ?? null, plan?.anchor_day ?? null, plan?.local_time ?? null, plan?.remind_at_ms ?? null,
      previousEntryId, completionRevision)
  }

  function repeatTask(pairId, task, id, completedAt, revision) {
    if (!task.time_zone || task.repeat_rule === 'none' ||
      get('SELECT entry_id FROM task_planning WHERE previous_entry_id=?', id)) return
    const next = nextTaskDeadline(task, completedAt)
    if (!next) return
    const { id: nextId } = get(`INSERT INTO pair_entries (pair_id, author_id, request_id, kind, text)
      VALUES (?,?,?,'task',?) RETURNING id`, pairId, task.author_id, randomUUID(), task.text)
    run(`INSERT INTO task_details (entry_id, created_at_ms, note, due_day, due_at_ms, assignee_id)
      VALUES (?,?,?,?,?,?)`, nextId, completedAt, task.note ?? '', next.dueDay, next.dueAt, task.assignee_id)
    saveTaskPlan(nextId, { ...task, remind_at_ms: next.remindAt }, id, revision)
    saveChecklist(nextId, taskChecklist(id))
  }

  function undoTaskRepeat(id, revision) {
    const next = get(`SELECT e.id, e.done, d.revision,
      EXISTS (SELECT 1 FROM task_checklist c WHERE c.entry_id=e.id AND c.done=1) AS checked
      FROM task_planning p JOIN pair_entries e ON e.id=p.entry_id JOIN task_details d ON d.entry_id=e.id
      WHERE p.previous_entry_id=? AND p.previous_completion_revision=? AND e.deleted=0`, id, revision)
    if (!next) return
    requireThat(!next.done && next.revision === 0 && !next.checked, 409, 'next_task_changed')
    run('DELETE FROM pair_entries WHERE id=?', next.id)
  }

  function changeTask(pairId, userId, input) {
    const { action, id } = input
    requireThat(Number.isSafeInteger(id) && id > 0, 400, 'invalid_action')
    const task = get(`SELECT e.text, e.author_id, e.done, e.deleted, q.note, q.due_day, q.due_at_ms, q.assignee_id,
      q.revision, q.completed_by, p.repeat_rule, p.remind_rule, p.time_zone, p.anchor_day, p.local_time, p.remind_at_ms
      FROM pair_entries e LEFT JOIN task_details q ON q.entry_id = e.id
      LEFT JOIN task_planning p ON p.entry_id = e.id
      WHERE e.pair_id = ? AND e.id = ? AND e.kind = 'task'`, pairId, id)
    requireThat(task && (!task.deleted || action === 'task.delete'), 404, 'entry_missing')
    if (action === 'task.delete') {
      if (!task.deleted) {
        run("UPDATE pair_entries SET deleted=1, text='' WHERE id=?", id)
        run("UPDATE task_details SET note='', due_day=NULL, due_at_ms=NULL, assignee_id=NULL, completed_at_ms=NULL, completed_by=NULL WHERE entry_id=?", id)
        if (task.time_zone) saveTaskPlan(id, null)
        run('DELETE FROM task_checklist WHERE entry_id=?', id)
      }
      return
    }
    if (action === 'task.check') {
      requireThat(!task.done, 409, 'task_already_done')
      const { item_id, done } = input
      requireThat(typeof item_id === 'string' && typeof done === 'boolean', 400, 'invalid_checklist')
      requireThat(run('UPDATE task_checklist SET done=? WHERE entry_id=? AND item_id=?', Number(done), id, item_id).changes,
        404, 'checklist_item_missing')
      return
    }
    if (action === 'task.claim') {
      requireThat(!task.done, 409, 'task_already_done')
      if (task.assignee_id === userId) return
      requireThat(task.assignee_id == null, 409, 'task_already_assigned')
      run(`INSERT INTO task_details (entry_id, assignee_id, revision) VALUES (?,?,1)
        ON CONFLICT(entry_id) DO UPDATE SET assignee_id=excluded.assignee_id, revision=task_details.revision+1`,
        id, userId)
      return
    }
    if (action === 'task.set' || action === 'task.undo') {
      const undo = action === 'task.undo'
      const revision = task.revision ?? 0
      const done = undo ? false : input.done
      requireThat(typeof done === 'boolean', 400, 'invalid_action')
      if (undo) {
        requireThat(Number.isSafeInteger(input.revision) && input.revision > 0, 400, 'invalid_action')
        if (!task.done && revision === input.revision + 1) return
        requireThat(task.done && task.completed_by === userId && revision === input.revision, 409, 'task_undo_expired')
        undoTaskRepeat(id, revision)
      } else {
        if (Boolean(task.done) === done) return
        requireThat(input.revision === undefined || input.revision === revision, 409, 'task_changed')
      }
      const completedAt = done ? now() : null
      run('UPDATE pair_entries SET done=? WHERE id=?', Number(done), id)
      run(`INSERT INTO task_details (entry_id, completed_at_ms, completed_by, revision) VALUES (?,?,?,1)
        ON CONFLICT(entry_id) DO UPDATE SET completed_at_ms=excluded.completed_at_ms, completed_by=excluded.completed_by,
        revision=task_details.revision+1`, id, completedAt, done ? userId : null)
      if (done) {
        repeatTask(pairId, task, id, completedAt, revision + 1)
        return { undo_task_revision: revision + 1 }
      }
      return
    }
    const fields = taskFields(userId, input)
    const [text, note, dueDay, dueAt, assigneeId] = fields
    const plan = readTaskPlan(input, dueDay, dueAt, task)
    const checklist = readChecklist(input.checklist)
    const planChanged = plan == null ? task.time_zone != null
      : Object.entries(plan).some(([field, value]) => task[field] !== value)
    const checklistChanged = checklist != null && JSON.stringify(checklist) !== JSON.stringify(taskChecklist(id))
    if (!planChanged && !checklistChanged &&
      [task.text, task.note ?? '', task.due_day, task.due_at_ms, task.assignee_id].every((field, i) => field === fields[i])) return
    requireThat(input.revision === (task.revision ?? 0), 409, 'task_changed')
    run('UPDATE pair_entries SET text=? WHERE id=?', text, id)
    run(`INSERT INTO task_details (entry_id, note, due_day, due_at_ms, assignee_id, revision) VALUES (?,?,?,?,?,1)
      ON CONFLICT(entry_id) DO UPDATE SET note=excluded.note, due_day=excluded.due_day, due_at_ms=excluded.due_at_ms,
      assignee_id=excluded.assignee_id, revision=task_details.revision+1`, id, note, dueDay, dueAt, assigneeId)
    if (planChanged) saveTaskPlan(id, plan)
    if (checklistChanged) saveChecklist(id, checklist)
  }

  function editContent(pairId, userId, input) {
    requireThat(input.pair_id === pairId, 409, 'pair_changed')
    limit('content:' + userId, 120, minute)
    const { action, id } = input
    return transaction(() => {
      if (action === 'message.read') {
        requireThat(Number.isSafeInteger(id) && id > 0, 400, 'invalid_action')
        requireThat(get(`SELECT 1 FROM pair_entries WHERE pair_id = ? AND id = ?
          AND kind = 'message' AND author_id <> ?`, pairId, id, userId), 404, 'entry_missing')
        run(`INSERT INTO chat_read_receipts (pair_id, user_id, through_id) VALUES (?, ?, ?)
          ON CONFLICT(pair_id, user_id) DO UPDATE SET through_id = excluded.through_id
          WHERE excluded.through_id > chat_read_receipts.through_id`, pairId, userId, id)
        return
      }
      if (action === 'message.react') {
        const { emoji } = input
        requireThat(Number.isSafeInteger(id) && (emoji === null || reactionEmojis.has(emoji)), 400, 'invalid_action')
        requireThat(visibleMessage(pairId, userId, id), 404, 'entry_missing')
        if (emoji === null) run('DELETE FROM chat_reactions WHERE entry_id=? AND user_id=?', id, userId)
        else run(`INSERT INTO chat_reactions (entry_id,user_id,emoji) VALUES (?,?,?)
          ON CONFLICT(entry_id,user_id) DO UPDATE SET emoji=excluded.emoji`, id, userId, emoji)
        return
      }
      if (action === 'message.edit' || action === 'message.hide' || action === 'message.delete') {
        requireThat(Number.isSafeInteger(id) && id > 0, 400, 'invalid_action')
        const message = visibleMessage(pairId, userId, id)
        if (!message && action === 'message.hide' &&
          get(`SELECT 1 FROM chat_message_hidden h JOIN pair_entries e ON e.id=h.entry_id
            WHERE h.entry_id=? AND h.user_id=? AND e.pair_id=?`, id, userId, pairId)) return
        if (!message && action === 'message.delete' &&
          get(`SELECT 1 FROM pair_entries WHERE id=? AND pair_id=? AND author_id=? AND kind='message' AND deleted=1`,
            id, pairId, userId)) return
        requireThat(message, 404, 'entry_missing')
        if (action === 'message.hide') {
          run('INSERT INTO chat_message_hidden VALUES (?,?)', id, userId)
          return
        }
        requireThat(message.author_id === userId, 403, 'not_message_author')
        if (action === 'message.delete') {
          run("UPDATE pair_entries SET deleted=1, text='' WHERE id=?", id)
          run('DELETE FROM chat_attachments WHERE entry_id=?', id)
          run('DELETE FROM chat_requests WHERE entry_id=?', id)
          run('DELETE FROM chat_reactions WHERE entry_id=?', id)
          return
        }
        requireThat(message.attachment == null && message.chat_request == null, 400, 'not_text_message')
        const text = shortText(input.text, 500)
        if (text !== message.text) {
          run('UPDATE pair_entries SET text=? WHERE id=?', text, id)
          run(`INSERT INTO chat_message_details (entry_id, edited_at_ms) VALUES (?,?)
            ON CONFLICT(entry_id) DO UPDATE SET edited_at_ms=excluded.edited_at_ms`, id, now())
        }
        return
      }
      if (['task.set', 'task.edit', 'task.delete', 'task.claim', 'task.undo', 'task.check'].includes(action)) {
        return changeTask(pairId, userId, input)
      }
      if (action === 'folder.remove') {
        requireThat(Number.isSafeInteger(id), 400, 'invalid_action')
        requireThat(get("SELECT id FROM pair_entries WHERE pair_id=? AND id=? AND kind='folder'", pairId, id), 404, 'entry_missing')
        run('UPDATE pair_entries SET deleted=1 WHERE pair_id=? AND (id=? OR folder_id=?)', pairId, id, id)
        return
      }
      const kinds = {
        'message.add': 'message', 'message.request.add': 'message', 'task.add': 'task', 'folder.add': 'folder', 'idea.add': 'idea'
      }
      requireThat(Object.hasOwn(kinds, action), 400, 'invalid_action')
      const kind = kinds[action]
      const task = kind === 'task' ? taskFields(userId, input) : null
      const request = action === 'message.request.add' ? chatRequest(input.request) : null
      const payload = request === null ? null : JSON.stringify(request)
      const text = request === null
        ? task?.[0] ?? shortText(input.text, kind === 'folder' ? 64 : 500)
        : chatRequestText(request)
      requireThat(typeof input.request_id === 'string' && /^[a-zA-Z0-9-]{16,64}$/.test(input.request_id), 400, 'invalid_request_id')
      const folderId = kind === 'idea' ? id : null
      const replyTo = kind === 'message' ? input.reply_to ?? null : null
      const plan = task === null ? null : readTaskPlan(input, task[2], task[3])
      const checklist = task === null ? null : readChecklist(input.checklist)
      const creationHash = task === null ? null : hash(JSON.stringify(plan || checklist?.length ? [...task, plan, checklist ?? []] : task))
      const previous = get(`SELECT e.kind,e.text,e.folder_id,d.reply_to,q.creation_hash,r.payload
        FROM pair_entries e LEFT JOIN chat_message_details d ON d.entry_id=e.id
        LEFT JOIN chat_requests r ON r.entry_id=e.id
        LEFT JOIN task_details q ON q.entry_id=e.id
        WHERE e.pair_id=? AND e.author_id=? AND e.request_id=?`,
        pairId, userId, input.request_id)
      if (previous) {
        if (previous.kind === 'task' && task !== null && previous.creation_hash != null) {
          requireThat(previous.creation_hash === creationHash, 409, 'request_conflict')
          return
        }
        requireThat(previous.kind === kind && previous.text === text && previous.folder_id === folderId &&
          previous.reply_to === replyTo && previous.payload === payload &&
          !get(`SELECT a.entry_id FROM chat_attachments a JOIN pair_entries e ON e.id=a.entry_id
            WHERE e.pair_id=? AND e.author_id=? AND e.request_id=?`, pairId, userId, input.request_id),
          409, 'request_conflict')
        return
      }
      validateReply(pairId, userId, replyTo)
      if (kind === 'idea') {
        requireThat(Number.isSafeInteger(folderId) &&
          get("SELECT id FROM pair_entries WHERE pair_id=? AND id=? AND kind='folder' AND deleted=0", pairId, folderId),
          404, 'entry_missing')
      }
      const { id: entryId } = get(`INSERT INTO pair_entries (pair_id,author_id,request_id,kind,text,folder_id)
        VALUES (?,?,?,?,?,?) RETURNING id`, pairId, userId, input.request_id, kind, text, folderId)
      if (kind === 'message') run('INSERT INTO chat_message_times VALUES (?,?)', entryId, now())
      if (payload !== null) run('INSERT INTO chat_requests VALUES (?,?)', entryId, payload)
      if (task !== null) {
        const [, note, dueDay, dueAt, assigneeId] = task
        run(`INSERT INTO task_details (entry_id, created_at_ms, creation_hash, note, due_day, due_at_ms, assignee_id)
          VALUES (?,?,?,?,?,?,?)`, entryId, now(), creationHash, note, dueDay, dueAt, assigneeId)
        if (plan) saveTaskPlan(entryId, plan)
        if (checklist?.length) saveChecklist(entryId, checklist)
      }
      if (replyTo != null) run('INSERT INTO chat_message_details (entry_id, reply_to) VALUES (?,?)', entryId, replyTo)
    })
  }

  route('GET', '/v1/pair/content', request => {
    const { user_id } = authenticate(request)
    const pairId = activePair(user_id)?.pair_id ?? null
    if (pairId) markPresent(pairId, user_id)
    return contentState(pairId, user_id, request.chatCursor)
  })
  route('POST', '/v1/pair/content', async (request, read) => {
    const input = await read()
    const { user_id } = authenticate(request)
    const { pair_id } = requirePair(user_id)
    const change = editContent(pair_id, user_id, input)
    return { ...contentState(pair_id, user_id), ...change }
  })

  function attachmentPair(request, claimedPair) {
    const { user_id } = authenticate(request)
    const { pair_id } = requirePair(user_id)
    requireThat(claimedPair === pair_id, 409, 'pair_changed')
    return { user_id, pair_id }
  }

  async function uploadAttachment(request, metadata, body) {
    requireThat(typeof metadata === 'string' && metadata.length <= 8192, 400, 'invalid_attachment')
    const query = new URLSearchParams(metadata)
    const { user_id, pair_id } = attachmentPair(request, query.get('pair_id'))
    const text = (query.get('caption') ?? '').trim()
    const requestId = query.get('request_id') ?? ''
    const replyTo = query.has('reply_to') ? Number(query.get('reply_to')) : null
    const album = query.has('album_manifest_size')
    const manifestSize = Number(query.get('album_manifest_size'))
    requireThat(!album || Number.isSafeInteger(manifestSize) && manifestSize > 0 && manifestSize <= 32 * 1024,
      400, 'invalid_attachment')
    requireThat(text.length <= 500 && body, 400, 'invalid_attachment')
    requireThat(/^[a-zA-Z0-9-]{16,64}$/.test(requestId), 400, 'invalid_request_id')
    limit('attachments:' + user_id, 12, minute)
    requireThat(uploading.size < (album ? 1 : 2) && !uploading.has(user_id), 429, 'upload_in_progress')
    uploading.add(user_id)
    let reader
    try {
      reader = attachmentBody(body)
      const files = album
        ? albumMetadata((await reader.read(manifestSize))[0])
        : [attachmentMetadata(query.get('kind'), query.get('name'), query.get('mime'), Number(query.get('size')))]
      const totalSize = files.reduce((total, file) => total + file.size, 0)
      requireThat(totalSize <= albumLimit, 413, 'album_too_large')
      const chunks = []
      for (const file of files) chunks.push(await reader.read(file.size))
      await reader.finish()
      attachmentPair(request, pair_id)
      const messageId = transaction(() => {
        const previous = get(`SELECT e.id, e.text, a.kind, a.name, a.mime, a.size, d.reply_to
          FROM pair_entries e LEFT JOIN chat_attachments a ON a.entry_id=e.id
          LEFT JOIN chat_message_details d ON d.entry_id=e.id
          WHERE e.pair_id=? AND e.author_id=? AND e.request_id=?`, pair_id, user_id, requestId)
        if (previous) {
          const previousFiles = [previous, ...all(`SELECT 'photo' AS kind, name, mime, size
            FROM chat_album_photos WHERE entry_id = ? ORDER BY position`, previous.id)]
          requireThat(previous.text === text && previous.reply_to === replyTo && previousFiles.length === files.length &&
            files.every(({ kind, name, mime, size }, index) => {
              const file = previousFiles[index]
              return file.kind === kind && file.name === name && file.mime === mime && file.size === size
            }), 409, 'request_conflict')
          return previous.id
        }
        validateReply(pair_id, user_id, replyTo)
        const { used } = get(`SELECT COALESCE(SUM(size), 0) AS used FROM (
          SELECT a.size FROM chat_attachments a JOIN pair_entries e ON e.id=a.entry_id WHERE e.pair_id=?
          UNION ALL
          SELECT p.size FROM chat_album_photos p JOIN pair_entries e ON e.id=p.entry_id WHERE e.pair_id=?
        )`, pair_id, pair_id)
        requireThat(used + totalSize <= attachmentBudget, 409, 'attachment_storage_full')
        const { id } = get(`INSERT INTO pair_entries (pair_id,author_id,request_id,kind,text)
          VALUES (?,?,?,'message',?) RETURNING id`, pair_id, user_id, requestId, text)
        run('INSERT INTO chat_message_times VALUES (?,?)', id, now())
        if (replyTo != null) run('INSERT INTO chat_message_details (entry_id, reply_to) VALUES (?,?)', id, replyTo)
        const [{ kind, name, mime, size }] = files
        run('INSERT INTO chat_attachments VALUES (?,?,?,?,?)', id, kind, name, mime, size)
        chunks[0].forEach((bytes, part) => run('INSERT INTO chat_attachment_chunks VALUES (?,?,?)',
          id, part, bytes.buffer))
        for (let position = 1; position < files.length; position++) {
          const photo = files[position]
          run('INSERT INTO chat_album_photos VALUES (?,?,?,?,?)', id, position, photo.name, photo.mime, photo.size)
          chunks[position].forEach((bytes, part) => run('INSERT INTO chat_album_chunks VALUES (?,?,?,?)',
            id, position, part, bytes.buffer))
        }
        return id
      })
      return { ...contentState(pair_id, user_id), uploaded_message_id: messageId }
    } finally {
      uploading.delete(user_id)
      if (reader) await reader.close().catch(() => {})
    }
  }

  function downloadAttachment(request, query) {
    const { pair_id, user_id } = attachmentPair(request, query.get('pair_id'))
    const id = Number(query.get('id'))
    const position = Number(query.get('position') ?? 0)
    requireThat(Number.isSafeInteger(id) && id > 0 && Number.isSafeInteger(position) &&
      position >= 0 && position < albumPhotoLimit, 400, 'invalid_attachment')
    requireThat(visibleMessage(pair_id, user_id, id), 404, 'entry_missing')
    const attachment = position === 0
      ? get(`SELECT a.size FROM chat_attachments a JOIN pair_entries e ON e.id=a.entry_id
        WHERE e.pair_id=? AND e.id=? AND e.deleted=0`, pair_id, id)
      : get(`SELECT p.size FROM chat_album_photos p JOIN pair_entries e ON e.id=p.entry_id
        WHERE e.pair_id=? AND e.id=? AND e.deleted=0 AND p.position=?`, pair_id, id, position)
    requireThat(attachment, 404, 'entry_missing')
    let part = 0
    return new Response(new ReadableStream({
      pull(controller) {
        const chunk = position === 0
          ? get('SELECT bytes FROM chat_attachment_chunks WHERE entry_id=? AND part=?', id, part)
          : get('SELECT bytes FROM chat_album_chunks WHERE entry_id=? AND position=? AND part=?', id, position, part)
        part++
        requireThat(chunk, 404, 'entry_missing')
        controller.enqueue(new Uint8Array(chunk.bytes))
        if (part * attachmentChunk >= attachment.size) controller.close()
      },
    }), { headers: {
      'Content-Type': 'application/octet-stream',
      'Content-Length': String(attachment.size),
      'Content-Disposition': 'attachment',
      'Cache-Control': 'private, no-store',
      'X-Content-Type-Options': 'nosniff'
    } })
  }
  route('POST', '/v1/demo/content', async (request, read) => {
    const input = await read()
    const demo = demoSession(request)
    editContent(demo.pair_id, demo.user_id, input)
    return demoState(demo)
  })

  function demoState(demo) {
    markPresent(demo.pair_id, demo.user_id)
    return {
      name: get('SELECT name FROM users WHERE id = ?', demo.user_id).name,
      expires_at: iso(demo.expires_at),
      content: contentState(demo.pair_id, demo.user_id),
      location: locationStatus(demo.pair_id, demo.user_id)
    }
  }

  route('POST', '/v1/demo/pair', async (request, read) => {
    limit('demo-join:' + request.address, 30, 15 * minute)
    const key = demoKey(request)
    const token = (await read()).token
    requireThat(typeof token === 'string' && /^[A-Za-z0-9_-]{43}$/.test(token), 400, 'invalid_invite')
    const tokenHash = hash(token)
    return transaction(() => {
      const existing = get('SELECT * FROM demo_sessions WHERE token_hash = ?', key)
      if (existing) {
        requireThat(existing.expires_at > now() && existing.invite_hash === tokenHash, 409, 'already_paired')
        return demoState(existing)
      }
      const user = randomUUID()
      run('INSERT INTO users (id,email,name) VALUES (?,?,?)', user, user + '@demo.together.invalid', 'Демо · Саша')
      const pair = acceptInvite(user, tokenHash)
      const expires = now() + day
      run('INSERT INTO demo_sessions (token_hash,invite_hash,user_id,pair_id,expires_at) VALUES (?,?,?,?,?)',
        key, tokenHash, user, pair, expires)
      return demoState({ user_id: user, pair_id: pair, expires_at: expires })
    })
  })

  route('GET', '/v1/demo/state', request => demoState(demoSession(request)))

  route('PATCH', '/v1/demo/profile', async (request, read) => {
    const name = shortText((await read()).name, 64)
    const demo = demoSession(request)
    run('UPDATE users SET name = ? WHERE id = ?', 'Демо · ' + name, demo.user_id)
    return demoState(demo)
  })

  route('DELETE', '/v1/demo/pair', request => endPair(demoSession(request).pair_id))

  function locationStatus(pairId, userId) {
    if (!get('SELECT 1 FROM location_settings WHERE pair_id = ? AND user_id = ?', pairId, userId)) {
      return { status: 'not_sharing' }
    }
    const point = get(`SELECT l.*, a.area_since, a.speed_mps, a.battery_percent, p.home_since,
        w.confirmed_at IS NOT NULL AS home_monitored FROM latest_locations l
      LEFT JOIN home_watch w ON w.pair_id = l.pair_id AND w.user_id = l.user_id AND w.confirmed_at = l.captured_at
      LEFT JOIN map_preferences p ON p.pair_id = l.pair_id AND p.user_id = l.user_id
      LEFT JOIN location_activity a ON a.pair_id = l.pair_id AND a.user_id = l.user_id AND a.observed_at = l.captured_at
      WHERE l.pair_id = ? AND l.user_id = ? AND l.expires_at > ?`, pairId, userId, now())
    return point ? { status: 'available', location: locationFields(point) } : { status: 'no_data' }
  }

  route('GET', '/v1/pair/location', request => {
    const pair = requirePair(authenticate(request).user_id)
    return locationStatus(pair.pair_id, pair.partner_id)
  })

  route('GET', '/v1/pair/state', request => {
    const { user_id } = authenticate(request)
    const pair = activePair(user_id)
    if (!pair) return { pair: null }
    markPresent(pair.pair_id, user_id)
    const settings = get('SELECT * FROM map_preferences WHERE pair_id = ? AND user_id = ?', pair.pair_id, user_id)
    const sharing = get('SELECT enabled_at FROM location_settings WHERE pair_id = ? AND user_id = ?', pair.pair_id, user_id)
    return {
      sharing_since: sharing?.enabled_at ?? null,
      my_home: settings?.home_lat == null ? null : { lat: settings.home_lat, lon: settings.home_lon },
      share_battery: settings?.share_battery == null ? null : Boolean(settings.share_battery),
      pair: {
        id: pair.pair_id,
        partner: get('SELECT id, name, avatar_url FROM users WHERE id = ?', pair.partner_id)
      },
      location_sharing: Boolean(sharing),
      my_location: locationStatus(pair.pair_id, user_id),
      partner_location: locationStatus(pair.pair_id, pair.partner_id)
    }
  })

  function setBattery(pairId, userId, enabled) {
    run(`INSERT INTO map_preferences (pair_id, user_id, share_battery) VALUES (?, ?, ?)
      ON CONFLICT(pair_id, user_id) DO UPDATE SET share_battery = excluded.share_battery`,
      pairId, userId, enabled ? 1 : 0)
    if (!enabled) run('UPDATE location_activity SET battery_percent = NULL WHERE pair_id = ? AND user_id = ?', pairId, userId)
  }

  route('PATCH', '/v1/me/map-settings', async (request, read) => {
    const { pair_id, home, share_battery } = await read()
    const { user_id } = authenticate(request)
    const pair = requirePair(user_id)
    requireThat(pair_id === pair.pair_id, 409, 'pair_changed')
    requireThat((home !== undefined) !== (share_battery !== undefined), 400, 'invalid_map_setting')
    if (home !== undefined) {
      requireThat(home === null || (Number.isFinite(home.lat) && Math.abs(home.lat) <= 90 &&
        Number.isFinite(home.lon) && Math.abs(home.lon) <= 180), 400, 'invalid_home')
      transaction(() => {
        run('DELETE FROM home_watch WHERE pair_id = ? AND user_id = ?', pair_id, user_id)
        run(`INSERT INTO map_preferences (pair_id, user_id, home_lat, home_lon) VALUES (?, ?, ?, ?)
          ON CONFLICT(pair_id, user_id) DO UPDATE SET home_lat = excluded.home_lat,
            home_lon = excluded.home_lon, home_since = NULL`, pair_id, user_id, home?.lat ?? null, home?.lon ?? null)
      })
    } else {
      requireThat(typeof share_battery === 'boolean', 400, 'invalid_battery_setting')
      requireThat(get('SELECT 1 FROM location_settings WHERE pair_id = ? AND user_id = ?', pair_id, user_id),
        403, 'sharing_disabled')
      transaction(() => setBattery(pair_id, user_id, share_battery))
    }
    const current = locationStatus(pair_id, user_id)
    if (current.location) notify(pair.partner_id, pair_id, { type: 'location.updated', location: current.location })
    return { saved: true }
  })

  route('PATCH', '/v1/me/location-sharing', async (request, read) => {
    const { enabled, pair_id, share_battery } = await read()
    requireThat(typeof enabled === 'boolean', 400, 'invalid_enabled')
    requireThat(share_battery === undefined || (enabled && typeof share_battery === 'boolean' &&
      typeof pair_id === 'string'), 400, 'invalid_battery_setting')
    return setSharing(authenticate(request).user_id, enabled, pair_id, share_battery)
  })

  function setSharing(user_id, enabled, expectedPair, shareBattery) {
    const { pair_id, partner_id } = requirePair(user_id)
    requireThat(expectedPair === undefined || expectedPair === pair_id, 409, 'pair_changed')
    if (enabled) {
      const result = transaction(() => {
        const inserted = run(`
          INSERT INTO location_settings (pair_id, user_id, enabled_at) VALUES (?, ?, ?)
          ON CONFLICT(pair_id, user_id) DO NOTHING
        `, pair_id, user_id, now())
        if (shareBattery !== undefined) setBattery(pair_id, user_id, shareBattery)
        return inserted
      })
      if (result.changes) notify(partner_id, pair_id, { type: 'location.sharing_enabled' })
    } else {
      transaction(() => {
        run('DELETE FROM latest_locations WHERE pair_id = ? AND user_id = ?', pair_id, user_id)
        run('DELETE FROM location_settings WHERE pair_id = ? AND user_id = ?', pair_id, user_id)
        run('UPDATE map_preferences SET home_since = NULL, share_battery = NULLIF(share_battery, 1) WHERE pair_id = ? AND user_id = ?', pair_id, user_id)
      })
      notify(partner_id, pair_id, { type: 'location.hidden', reason: 'sharing_disabled' })
    }
    return enabled ? { enabled, sharing_since: get(
      'SELECT enabled_at FROM location_settings WHERE pair_id = ? AND user_id = ?', pair_id, user_id
    ).enabled_at } : { enabled }
  }

  function saveLocation(userId, input, socketPairId) {
    const { pair_id, partner_id } = requirePair(userId)
    if (socketPairId !== undefined) requireThat(socketPairId === pair_id, 403, 'pair_changed')
    const { lat, lon, accuracy_m, captured_at, pair_id: inputPairId, speed_mps, battery_percent } = input
    requireThat(inputPairId === undefined || inputPairId === pair_id, 409, 'pair_changed')
    requireThat(Number.isFinite(lat) && lat >= -90 && lat <= 90 &&
      Number.isFinite(lon) && lon >= -180 && lon <= 180 &&
      Number.isFinite(accuracy_m) && accuracy_m >= 0, 400, 'invalid_location')
    requireThat(speed_mps === undefined || (Number.isFinite(speed_mps) && speed_mps >= 0 && speed_mps <= 150),
      400, 'invalid_speed')
    requireThat(battery_percent === undefined || (Number.isInteger(battery_percent) && battery_percent >= 0 && battery_percent <= 100),
      400, 'invalid_battery')
    const time = now()
    const captured = typeof captured_at === 'string' &&
      /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d{1,3})?Z$/.test(captured_at)
      ? Date.parse(captured_at) : NaN
    requireThat(Number.isFinite(captured) && captured <= time + minute, 400, 'invalid_captured_at')
    const setting = get('SELECT * FROM location_settings WHERE pair_id = ? AND user_id = ?', pair_id, userId)
    requireThat(setting, 403, 'sharing_disabled')
    const watchId = input.watch_id
    if (watchId !== undefined) {
      requireThat(typeof watchId === 'string' && /^[a-f0-9-]{36}$/.test(watchId), 400, 'invalid_watch')
      requireThat(inputPairId === pair_id && input.sharing_since === setting.enabled_at, 409, 'sharing_changed')
    }
    const expires = Math.min(time, captured) + locationTtl
    if (expires <= time || captured < setting.enabled_at || captured <= (setting.last_captured_at ?? -Infinity)) {
      return { accepted: false }
    }
    const point = { lat, lon, accuracy_m, captured_at: captured, received_at: time, expires_at: expires }
    const previous = get('SELECT * FROM latest_locations WHERE pair_id = ? AND user_id = ?', pair_id, userId)
    const area = get('SELECT * FROM location_activity WHERE pair_id = ? AND user_id = ?', pair_id, userId)
    const preferences = get('SELECT * FROM map_preferences WHERE pair_id = ? AND user_id = ?', pair_id, userId)
    const watch = watchId && get('SELECT * FROM home_watch WHERE pair_id = ? AND user_id = ? AND watch_id = ?',
      pair_id, userId, watchId)
    const activity = activityFor(point, previous, area, speed_mps, battery_percent, preferences, watch)
    activity.home_monitored = watchId !== undefined && activity.home_since != null
    transaction(() => {
      if (activity.home_monitored) {
        run('INSERT OR REPLACE INTO home_watch (pair_id, user_id, watch_id, since, confirmed_at) VALUES (?, ?, ?, ?, ?)',
          pair_id, userId, watchId, activity.home_since, captured)
      } else {
        run('DELETE FROM home_watch WHERE pair_id = ? AND user_id = ?', pair_id, userId)
      }
      if ((preferences?.home_since ?? null) !== activity.home_since) {
        run('UPDATE map_preferences SET home_since = ? WHERE pair_id = ? AND user_id = ?', activity.home_since, pair_id, userId)
      }
      run('INSERT OR REPLACE INTO latest_locations VALUES (?, ?, ?, ?, ?, ?, ?, ?)',
        pair_id, userId, lat, lon, accuracy_m, captured, time, expires)
      run(`INSERT OR REPLACE INTO location_activity
        (pair_id, user_id, anchor_lat, anchor_lon, area_since, last_area_fix, observed_at, speed_mps, battery_percent)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`, pair_id, userId, activity.anchor_lat, activity.anchor_lon,
        activity.area_since, activity.last_area_fix, activity.observed_at, activity.speed_mps, activity.battery_percent)
      run('UPDATE location_settings SET last_captured_at = ? WHERE pair_id = ? AND user_id = ?',
        captured, pair_id, userId)
    })
    notify(partner_id, pair_id, { type: 'location.updated', location: locationFields({ ...point, ...activity }) })
    return { accepted: true }
  }

  route('PUT', '/v1/demo/location', async (request, read) => {
    const { lat, lon } = await read()
    const demo = demoSession(request)
    limit('demo-point:' + demo.user_id, 120, minute)
    requireThat(Number.isFinite(lat) && Math.abs(lat) <= 90 && Number.isFinite(lon) && Math.abs(lon) <= 180, 400, 'invalid_location')
    setSharing(demo.user_id, true)
    const result = saveLocation(demo.user_id, { lat, lon, accuracy_m: 10, captured_at: iso(now()) }, demo.pair_id)
    requireThat(result.accepted, 409, 'point_repeated')
    return demoState(demo)
  })
  route('DELETE', '/v1/demo/location', request => {
    const demo = demoSession(request)
    setSharing(demo.user_id, false)
    return demoState(demo)
  })

  route('PUT', '/v1/me/location', async (request, read) => {
    const input = await read()
    const { user_id } = authenticate(request)
    limit('location:' + user_id, 120, minute)
    return saveLocation(user_id, input)
  })

  function receive(socket, raw) {
    let requestId = null
    try {
      requireThat(findSession(socket.tokenHash), 401, 'unauthorized')
      let input
      try {
        input = object(JSON.parse(raw.toString()))
      } catch {
        throw new ApiError(400, 'invalid_body')
      }
      requestId = shortText(input.request_id, 80)
      requireThat(input.type === 'location.publish', 400, 'unknown_event')
      limit('location:' + socket.userId, 120, minute)
      const result = saveLocation(socket.userId, object(input.location), socket.pairId)
      send(socket, { type: 'location.ack', request_id: requestId, ...result })
    } catch (error) {
      send(socket, { type: 'error', request_id: requestId, error: error instanceof ApiError ? error.message : 'internal_error' })
      if ([401, 409].includes(error.status) && activePair(socket.userId)?.pair_id !== socket.pairId) {
        socket.close(4003, 'Pair changed')
      } else if (error.status === 401) {
        socket.close(4001, 'Session expired')
      }
    }
  }

  function expireLocations() {
    const time = now()
    run('DELETE FROM home_watch WHERE confirmed_at <= ?', time - homeWatchRetention)
    run('DELETE FROM location_activity WHERE COALESCE(last_area_fix, observed_at) <= ?', time - locationAreaRetention)
    const expired = all('DELETE FROM latest_locations WHERE expires_at <= ? RETURNING pair_id, user_id', time)
    for (const point of expired) {
      run('UPDATE map_preferences SET home_since = NULL WHERE pair_id = ? AND user_id = ?', point.pair_id, point.user_id)
      const pair = activePair(point.user_id)
      if (pair?.pair_id === point.pair_id) {
        notify(pair.partner_id, pair.pair_id, { type: 'location.hidden', reason: 'expired' })
      }
    }
  }

  function expireSessions() {
    const time = now()
    for (const demo of all('SELECT pair_id FROM demo_sessions WHERE expires_at <= ?', time)) endPair(demo.pair_id)
    run('DELETE FROM phone_logins WHERE expires_at <= ?', time)
    run('DELETE FROM email_codes WHERE expires_at <= ?', time)
    run('DELETE FROM invites WHERE expires_at <= ?', time)
    run('DELETE FROM sessions WHERE expires_at <= ?', time)
    for (const socket of clients()) {
      if (!findSession(socket.tokenHash)) socket.close(4001, 'Session expired')
      else if (activePair(socket.userId)?.pair_id !== socket.pairId) socket.close(4003, 'Pair changed')
    }
  }

  return { routes, authenticate, requirePair, send, receive, expireLocations, expireSessions, issueSession,
    uploadAttachment, downloadAttachment }
}

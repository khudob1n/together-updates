import { createHash, randomBytes } from 'node:crypto'
import { createRemoteJWKSet, jwtVerify } from 'jose'
import { ApiError, registrationDetails, registrationLifetime, requireThat } from './api.js'

const issuer = 'https://oauth.telegram.org'
const origin = 'https://together-api.khudobin-vs1.workers.dev'
const callback = origin + '/v1/auth/telegram/callback'
// The redirect URI used to redeem the code must exactly match the initial request.
const clients = {
  android: { sdk: 'android_sdk', redirect: 'https://app1560010870-login.tg.dev/tglogin', prefix: 'native:' },
  ios: { sdk: 'ios_sdk', redirect: 'https://app912596079-login.tg.dev', prefix: 'ios:' },
  'ios-relay': { sdk: 'ios_sdk', redirect: callback, prefix: 'ios-relay:' },
}
const keys = createRemoteJWKSet(new URL(issuer + '/.well-known/jwks.json'))
function telegramPicture(value) {
  if (typeof value !== 'string' || value.length > 1024) return null
  try {
    const url = new URL(value)
    if (url.protocol === 'https:' && !url.username && !url.password && !url.port &&
        ((url.hostname === 't.me' && url.pathname.startsWith('/i/userpic/')) ||
         (/^cdn[0-9]*\.telesco\.pe$/.test(url.hostname) && url.pathname.startsWith('/file/')) ||
         url.hostname.endsWith('.telegram.org'))) return url.href
  } catch {
    // Telegram can omit a photo or provide an unusable URL.
  }
  return null
}

const random = () => randomBytes(32).toString('base64url')
const digest = value => createHash('sha256').update(value).digest('base64url')
const validToken = value => typeof value === 'string' && /^[A-Za-z0-9_-]{43}$/.test(value)

export function createTelegramAuth({ sql, transaction, issueSession, env }) {
  const clientId = env.TELEGRAM_CLIENT_ID
  const clientSecret = env.TELEGRAM_CLIENT_SECRET
  const enabled = /^[0-9]+$/.test(clientId ?? '') && Boolean(clientSecret)

  async function start(platform, prepareOnDevice = false) {
    requireThat(enabled, 503, 'telegram_unconfigured')
    const native = clients[platform]
    const state = random()
    const secret = random()
    const verifier = random()
    const authorization = new URL(issuer + (native ? '/crossapp' : '/auth'))
    authorization.search = new URLSearchParams({
      client_id: clientId,
      redirect_uri: native?.redirect ?? callback,
      response_type: 'code',
      scope: 'openid profile',
      code_challenge: digest(verifier),
      code_challenge_method: 'S256'
    })
    if (native) authorization.searchParams.set(native.sdk, '1')
    else authorization.searchParams.set('state', state)
    // iOS requests the single-use deep link from Telegram over the phone's connection.
    // Only the public challenge leaves Together. The verifier stays in the login row.
    let url = prepareOnDevice ? authorization.href.replaceAll('+', '%20') : authorization.href
    if (native && !prepareOnDevice) {
      const response = await fetch(authorization, { redirect: 'manual', signal: AbortSignal.timeout(5_000) })
      requireThat(response.ok, 502, 'telegram_login_failed')
      const data = await response.json()
      url = data.url ?? data.result?.url
      requireThat(typeof url === 'string' && url.startsWith('tg://resolve?'), 502, 'telegram_login_failed')
    }
    sql.exec(`
      INSERT INTO telegram_logins (state_hash, poll_hash, verifier, expires_at)
      VALUES (?, ?, ?, ?)
    `, digest(native ? native.prefix + secret : state), digest(secret), verifier, Date.now() + 5 * 60_000)
    return { authorization_url: url, poll_token: secret }
  }

  async function complete(key, code, platform) {
    requireThat(enabled, 503, 'telegram_unconfigured')
    requireThat(validToken(key), 400, 'invalid_login')
    const native = clients[platform]
    const stateHash = digest(native ? native.prefix + key : key)
    const login = transaction(() => {
      const row = sql.exec(`
        SELECT verifier, expires_at FROM telegram_logins
        WHERE state_hash = ? AND verifier IS NOT NULL AND expires_at > ?
      `, stateHash, Date.now()).toArray()[0]
      if (row) sql.exec('UPDATE telegram_logins SET verifier = NULL WHERE state_hash = ?', stateHash)
      return row
    })
    requireThat(login, 400, 'invalid_login')
    try {
      requireThat(typeof code === 'string' && code.length > 0 && code.length <= 2048, 400, 'telegram_cancelled')
      const headers = { 'Content-Type': 'application/x-www-form-urlencoded' }
      if (!native) headers.Authorization = 'Basic ' + Buffer.from(clientId + ':' + clientSecret).toString('base64')
      const response = await fetch(issuer + '/token', {
        method: 'POST',
        redirect: 'manual',
        signal: AbortSignal.timeout(10_000),
        headers,
        body: new URLSearchParams({
          grant_type: 'authorization_code', client_id: clientId, code,
          redirect_uri: native?.redirect ?? callback, code_verifier: login.verifier
        })
      })
      requireThat(response.ok, 502, 'telegram_login_failed')
      const data = await response.json()
      const { payload } = await jwtVerify(data.id_token ?? data.result, keys, {
        issuer, audience: clientId, algorithms: ['RS256'], requiredClaims: ['sub', 'iat', 'exp']
      })
      requireThat(typeof payload.sub === 'string' && payload.sub.length > 0, 400, 'telegram_login_failed')
      const identity = createHash('sha256').update(clientId + ':' + payload.sub).digest('hex')
      const email = identity + '@telegram.together.invalid'
      const name = typeof payload.name === 'string' ? payload.name.trim().slice(0, 100) : null
      transaction(() => {
        const now = Date.now()
        const verified = sql.exec(`
          UPDATE telegram_logins SET email = ?, name = ?, expires_at = ?
          WHERE state_hash = ? AND expires_at > ?
        `, email, name, now + registrationLifetime, stateHash, now)
        requireThat(verified.rowsWritten === 1, 400, 'invalid_login')
        sql.exec('INSERT OR REPLACE INTO telegram_login_photos VALUES (?, ?)', stateHash, telegramPicture(payload.picture))
      })
    } catch (error) {
      const code = error instanceof ApiError ? error.message : 'telegram_login_failed'
      sql.exec('UPDATE telegram_logins SET failure = ? WHERE state_hash = ?', code, stateHash)
      throw new ApiError(400, code)
    }
  }

  function withLogin(token, operation) {
    requireThat(enabled && validToken(token), 400, 'invalid_login')
    const pollHash = digest(token)
    return transaction(() => {
      const login = sql.exec(`
        SELECT login.email, login.name, login.failure, photo.url, photo.state_hash AS has_photo
        FROM telegram_logins login LEFT JOIN telegram_login_photos photo ON photo.state_hash = login.state_hash
        WHERE poll_hash = ? AND expires_at > ?
      `, pollHash, Date.now()).toArray()[0]
      requireThat(login, 400, 'invalid_login')
      return operation(login, pollHash)
    })
  }

  function signIn(login, pollHash, name = login.name) {
    const session = issueSession(login.email, 'Телефон', undefined, name, login.has_photo ? login.url : undefined)
    sql.exec('DELETE FROM telegram_logins WHERE poll_hash = ?', pollHash)
    return { state: 'complete', ...session }
  }

  function accountExists(email) {
    return sql.exec('SELECT 1 FROM users WHERE email = ?', email).toArray().length > 0
  }

  function exchange(token) {
    return withLogin(token, (login, pollHash) => {
      if (login.failure) return { state: 'failed', error: login.failure }
      if (!login.email) return { state: 'pending' }
      if (!accountExists(login.email)) return { state: 'registration_required', name: login.name }
      return signIn(login, pollHash)
    })
  }

  function register(input) {
    return withLogin(input.poll_token, (login, pollHash) => {
      requireThat(login.email && !login.failure, 400, 'invalid_login')
      if (accountExists(login.email)) return signIn(login, pollHash)
      const { name, gender, birthDate } = registrationDetails(input)
      const session = signIn(login, pollHash, name)
      sql.exec('INSERT INTO user_registration (user_id, gender, birth_date) VALUES (?, ?, ?)',
        session.user.id, gender, birthDate)
      return session
    })
  }
  return { start, complete, exchange, register }
}

export const telegramSchema = `
CREATE TABLE IF NOT EXISTS telegram_logins (
  state_hash TEXT PRIMARY KEY, poll_hash TEXT NOT NULL UNIQUE,
  verifier TEXT, expires_at INTEGER NOT NULL, email TEXT, name TEXT, failure TEXT
);
CREATE TABLE IF NOT EXISTS telegram_login_photos (
  state_hash TEXT PRIMARY KEY REFERENCES telegram_logins(state_hash) ON DELETE CASCADE,
  url TEXT
);
`
// A Personal Team cannot sign universal links. A fixed handler hands the code back
// to Together. Only the initiating app has the poll token needed for PKCE exchange.
export const telegramReturnPage = `<!doctype html>
<html lang="ru"><head>
<meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="referrer" content="no-referrer">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'">
<title>Вернуться в Together</title>
<style>
  :root{color-scheme:light dark}
  body{margin:0;min-height:100svh;display:grid;place-items:center;font:17px/1.5 system-ui,sans-serif;text-align:center;background:#f2f6ff;color:#15213c}
  main{padding:24px;max-width:22rem}h1{font-size:28px;letter-spacing:-.03em}
  a{display:block;color:white;background:#2355c7;font-weight:600;padding:14px 22px;border-radius:16px;text-decoration:none}
  @media(prefers-color-scheme:dark){body{background:#101622;color:#edf2ff}a{background:#a9c5ff;color:#11274c}}
</style></head>
<body><main><h1>Together</h1><p>Чтобы завершить вход через Telegram, вернитесь в приложение.</p>
<a id="open" href="com.khudob1n.together://tglogin?error=cancelled">Вернуться в Together</a></main>
<script>
const params = new URLSearchParams(location.search);
history.replaceState(null, '', location.pathname);
const codes = params.getAll('code');
const link = document.getElementById('open');
if (!params.has('error') && codes.length === 1 && codes[0] && codes[0].length <= 2048) {
  link.href = 'com.khudob1n.together://tglogin?code=' + encodeURIComponent(codes[0]);
}
location.replace(link.href);
</script></body></html>`

export const invitePage = `<!doctype html><html lang="ru"><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Приглашение Together</title>
<h1>Приглашение в Together</h1>
<p>Откройте приложение, чтобы войти и подтвердить создание пары.</p>
<p><a id="open" hidden>Открыть Together</a></p>
<p id="error" hidden>Ссылка недействительна.</p>
<script>
const token = location.hash.slice(1);
if (/^[A-Za-z0-9_-]{43}$/.test(token)) {
  const link = document.getElementById('open');
  link.href = 'together://invite?token=' + token;
  link.hidden = false;
} else {
  document.getElementById('error').hidden = false;
}
</script></html>`

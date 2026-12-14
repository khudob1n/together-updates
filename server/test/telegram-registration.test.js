import assert from 'node:assert/strict'
import { createHash, randomBytes } from 'node:crypto'
import test from 'node:test'
import { createApi } from '../src/api.js'
import { openDatabase } from '../src/db.js'
import { createTelegramAuth, telegramSchema } from '../src/telegram.js'

const digest = value => createHash('sha256').update(value).digest('base64url')
const token = () => randomBytes(32).toString('base64url')

function fixture(t) {
  const sqlite = openDatabase(':memory:')
  t.after(() => sqlite.close())
  sqlite.exec(telegramSchema)
  const db = {
    run: (query, ...values) => sqlite.prepare(query).run(...values),
    get: (query, ...values) => sqlite.prepare(query).get(...values),
    all: (query, ...values) => sqlite.prepare(query).all(...values),
    transaction(operation) {
      sqlite.exec('BEGIN')
      try {
        const result = operation()
        sqlite.exec('COMMIT')
        return result
      } catch (error) {
        sqlite.exec('ROLLBACK')
        throw error
      }
    },
  }
  const api = createApi({ db, clients: () => [] })
  const auth = createTelegramAuth({
    sql: {
      exec(query, ...values) {
        return /^\s*SELECT\b/.test(query) ? { toArray: () => db.all(query, ...values) }
          : { rowsWritten: db.run(query, ...values).changes }
      },
    },
    transaction: db.transaction,
    issueSession: api.issueSession,
    env: { TELEGRAM_CLIENT_ID: '123', TELEGRAM_CLIENT_SECRET: 'test-secret' },
  })
  function login(email, name = 'Имя из Telegram', expiresAt = Date.now() + 60_000) {
    const pollToken = token()
    db.run('INSERT INTO telegram_logins (state_hash, poll_hash, email, name, expires_at) VALUES (?, ?, ?, ?, ?)',
      digest(token()), digest(pollToken), email, name, expiresAt)
    return pollToken
  }
  return { api, auth, db, login }
}

test('new Telegram accounts need valid profile details before a session is issued', t => {
  const { api, auth, db, login } = fixture(t)
  const email = 'a'.repeat(64) + '@telegram.together.invalid'
  const pollToken = login(email)
  assert.deepEqual(auth.exchange(pollToken), { state: 'registration_required', name: 'Имя из Telegram' })
  assert.equal(db.get('SELECT COUNT(*) AS count FROM users').count, 0)
  assert.equal(db.get('SELECT COUNT(*) AS count FROM sessions').count, 0)

  const profile = { poll_token: pollToken, name: '  Анна  ', gender: 'female', birth_date: '2000-02-29' }
  assert.throws(() => auth.register({ ...profile, name: '' }), { message: 'invalid_name' })
  assert.throws(() => auth.register({ ...profile, gender: null }), { message: 'invalid_gender' })
  assert.throws(() => auth.register({ ...profile, birth_date: '2001-02-29' }), { message: 'invalid_birth_date' })
  assert.throws(() => auth.register({ ...profile, birth_date: '2999-01-01' }), { message: 'invalid_birth_date' })
  assert.throws(() => auth.register({ ...profile, poll_token: login(null) }), { message: 'invalid_login' })
  assert.throws(() => auth.register({ ...profile, poll_token: login(email, null, Date.now() - 1) }),
    { message: 'invalid_login' })

  const result = auth.register(profile)
  assert.equal(result.state, 'complete')
  assert.equal(result.user.name, 'Анна')
  assert.equal(result.user.birth_date, undefined)
  const details = db.get('SELECT * FROM user_registration WHERE user_id = ?', result.user.id)
  assert.equal(details.gender, 'female')
  assert.equal(details.birth_date, '2000-02-29')
  assert.equal(api.authenticate({ authorization: 'Bearer ' + result.access_token }).user_id, result.user.id)
  assert.throws(() => auth.register(profile), { message: 'invalid_login' })
})

test('existing Telegram accounts sign in and retain their original profile', t => {
  const { api, auth, db, login } = fixture(t)
  const email = 'b'.repeat(64) + '@telegram.together.invalid'
  const original = api.issueSession(email, 'Телефон', undefined, 'Саша')
  const reply = auth.exchange(login(email, 'Другое имя'))
  assert.equal(reply.state, 'complete')
  assert.equal(reply.user.id, original.user.id)
  assert.equal(reply.user.name, 'Саша')
  assert.equal(db.get('SELECT COUNT(*) AS count FROM user_registration').count, 0)
})

test('native Telegram logins bind the platform, redirect URI and one-time PKCE verifier', async t => {
  const { auth } = fixture(t)
  const calls = []
  t.mock.method(globalThis, 'fetch', async (url, options) => {
    const target = new URL(url)
    calls.push({ target, options })
    if (target.pathname === '/crossapp') return Response.json({ url: 'tg://resolve?domain=test' })
    return new Response(null, { status: 400 })
  })
  for (const [platform, flag, redirect] of [
    ['ios', 'ios_sdk', 'https://app912596079-login.tg.dev'],
    ['ios-relay', 'ios_sdk', 'https://together-api.khudobin-vs1.workers.dev/v1/auth/telegram/callback'],
    ['android', 'android_sdk', 'https://app1560010870-login.tg.dev/tglogin']
  ]) {
    const { poll_token } = await auth.start(platform)
    const start = calls.shift().target.searchParams
    assert.equal(start.get(flag), '1')
    assert.equal(start.get('redirect_uri'), redirect)
    assert.equal(start.get('code_challenge_method'), 'S256')
    const other = platform === 'ios' ? 'ios-relay' : 'ios'
    await assert.rejects(auth.complete(poll_token, 'test', other), { message: 'invalid_login' })
    assert.equal(calls.length, 0)
    await assert.rejects(auth.complete(poll_token, 'test', platform), { message: 'telegram_login_failed' })
    const { target, options } = calls.shift()
    assert.equal(target.href, 'https://oauth.telegram.org/token')
    assert.equal(options.body.get('redirect_uri'), redirect)
    assert.equal(digest(options.body.get('code_verifier')), start.get('code_challenge'))
    await assert.rejects(auth.complete(poll_token, 'test', platform), { message: 'invalid_login' })
    assert.equal(calls.length, 0)
  }
})

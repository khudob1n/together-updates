import { createHash, createHmac, randomBytes, randomInt, randomUUID, timingSafeEqual } from 'node:crypto'

const minute = 60_000
const day = 24 * 60 * minute
const inviteCodeLifetime = 10 * minute
const onlineWindow = 45_000
const presenceWriteInterval = 10_000
const attachmentLimit = 20 * 1024 * 1024
const attachmentBudget = 512 * 1024 * 1024
const attachmentChunk = 512 * 1024
const reactionEmojis = new Set(['❤️', '👍', '😂', '😮', '😢', '🔥'])
const secret = () => randomBytes(32).toString('base64url')
const sixDigitCode = () => String(randomInt(1_000_000)).padStart(6, '0')
const hash = value => createHash('sha256').update(value).digest('hex')
const iso = value => new Date(value).toISOString()
const locationFields = ({ lat, lon, accuracy_m, captured_at, received_at, expires_at }) => ({
  lat, lon, accuracy_m, captured_at: iso(captured_at), received_at: iso(received_at), expires_at: iso(expires_at)
})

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

async function readAttachment(body, size) {
  const chunks = []
  let length = 0
  for await (const bytes of body) {
    requireThat(length + bytes.byteLength <= size, 413, 'file_too_large')
    let offset = 0
    while (offset < bytes.byteLength) {
      const position = length % attachmentChunk
      if (position === 0) chunks.push(new Uint8Array(Math.min(attachmentChunk, size - length)))
      const chunk = chunks.at(-1)
      const count = Math.min(chunk.byteLength - position, bytes.byteLength - offset)
      chunk.set(bytes.subarray(offset, offset + count), position)
      offset += count
      length += count
    }
  }
  requireThat(length === size, 400, 'invalid_attachment')
  return chunks
}

function isTelegramIdentity(email) {
  return /^[a-f0-9]{64}@telegram\.together\.invalid$/.test(email)
}

function emailAddress(value) {
  const email = shortText(value, 254).toLowerCase()
  requireThat(/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email), 400, 'invalid_email')
  return email
}

export function createApi({
  db, clients, limit, otpSecret, sendCode, allowedEmails,
  inviteUrl = 'together://invite', locationTtl = 15 * minute, now = Date.now
}) {
  const { run, get, all, transaction } = db
  const routes = new Map()
  const uploading = new Set()
  const route = (method, path, handler) => routes.set(method + ' ' + path, handler)

  function checkEmail(email) {
    requireThat(!isTelegramIdentity(email) && !email.endsWith('@demo.together.invalid') && (!allowedEmails || allowedEmails.has(email)), 403, 'email_not_allowed')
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
    if (session && (isTelegramIdentity(session.email) || !allowedEmails || allowedEmails.has(session.email))) return session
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
    const partner = get(`SELECT u.name, p.last_seen_at FROM users u LEFT JOIN pair_presence p
      ON p.user_id=u.id AND p.pair_id=? WHERE u.id=?`, pair.pair_id, pair.partner_id)
    const age = partner.last_seen_at == null ? null : Math.max(0, now() - partner.last_seen_at)
    return { partner: {
      name: partner.name,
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
      run('DELETE FROM latest_locations WHERE pair_id = ?', pairId)
      run('DELETE FROM location_settings WHERE pair_id = ?', pairId)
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

  function contentState(pairId, userId) {
    const content = { pair_id: pairId, messages: [], tasks: [], folders: [] }
    if (!pairId) return content
    const folders = new Map()
    const reactions = new Map()
    for (const row of all(`
      SELECT r.entry_id, r.emoji, COUNT(*) AS count, MAX(r.user_id = ?) AS mine
      FROM chat_reactions r JOIN pair_entries e ON e.id = r.entry_id
      WHERE e.pair_id = ? GROUP BY r.entry_id, r.emoji ORDER BY r.emoji`, userId, pairId)) {
      if (!reactions.has(row.entry_id)) reactions.set(row.entry_id, [])
      reactions.get(row.entry_id).push({ emoji: row.emoji, count: row.count, mine: Boolean(row.mine) })
    }
    const rows = all(`SELECT e.*, a.kind AS attachment_kind, a.name, a.mime, a.size
      FROM pair_entries e LEFT JOIN chat_attachments a ON a.entry_id = e.id
      WHERE e.pair_id = ? AND e.deleted = 0 ORDER BY e.id`, pairId)
    for (const row of rows) {
      switch (row.kind) {
        case 'message': {
          const message = { id: row.id, text: row.text || row.name, mine: row.author_id === userId }
          if (row.attachment_kind) {
            message.caption = row.text
            message.attachment = { kind: row.attachment_kind, name: row.name, mime: row.mime, size: row.size }
          }
          if (reactions.has(row.id)) message.reactions = reactions.get(row.id)
          content.messages.push(message)
          break
        }
        case 'task':
          content.tasks.push({ id: row.id, text: row.text, done: Boolean(row.done) })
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
    return content
  }

  function editContent(pairId, userId, input) {
    requireThat(input.pair_id === pairId, 409, 'pair_changed')
    limit('content:' + userId, 120, minute)
    const { action, id } = input
    transaction(() => {
      if (action === 'message.react') {
        const { emoji } = input
        requireThat(Number.isSafeInteger(id) && (emoji === null || reactionEmojis.has(emoji)), 400, 'invalid_action')
        requireThat(get("SELECT id FROM pair_entries WHERE pair_id=? AND id=? AND kind='message' AND deleted=0", pairId, id),
          404, 'entry_missing')
        if (emoji === null) run('DELETE FROM chat_reactions WHERE entry_id=? AND user_id=?', id, userId)
        else run(`INSERT INTO chat_reactions (entry_id,user_id,emoji) VALUES (?,?,?)
          ON CONFLICT(entry_id,user_id) DO UPDATE SET emoji=excluded.emoji`, id, userId, emoji)
        return
      }
      if (action === 'task.set') {
        requireThat(typeof input.done === 'boolean' && Number.isSafeInteger(id), 400, 'invalid_action')
        requireThat(get("SELECT id FROM pair_entries WHERE pair_id=? AND id=? AND kind='task' AND deleted=0", pairId, id),
          404, 'entry_missing')
        run('UPDATE pair_entries SET done=? WHERE pair_id=? AND id=?', Number(input.done), pairId, id)
        return
      }
      if (action === 'folder.remove') {
        requireThat(Number.isSafeInteger(id), 400, 'invalid_action')
        requireThat(get("SELECT id FROM pair_entries WHERE pair_id=? AND id=? AND kind='folder'", pairId, id), 404, 'entry_missing')
        run('UPDATE pair_entries SET deleted=1 WHERE pair_id=? AND (id=? OR folder_id=?)', pairId, id, id)
        return
      }
      const kinds = { 'message.add': 'message', 'task.add': 'task', 'folder.add': 'folder', 'idea.add': 'idea' }
      requireThat(Object.hasOwn(kinds, action), 400, 'invalid_action')
      const kind = kinds[action]
      const text = shortText(input.text, kind === 'folder' ? 64 : 500)
      requireThat(typeof input.request_id === 'string' && /^[a-zA-Z0-9-]{16,64}$/.test(input.request_id), 400, 'invalid_request_id')
      const folderId = kind === 'idea' ? id : null
      const previous = get('SELECT kind,text,folder_id FROM pair_entries WHERE pair_id=? AND author_id=? AND request_id=?',
        pairId, userId, input.request_id)
      if (previous) {
        requireThat(previous.kind === kind && previous.text === text && previous.folder_id === folderId &&
          !get(`SELECT a.entry_id FROM chat_attachments a JOIN pair_entries e ON e.id=a.entry_id
            WHERE e.pair_id=? AND e.author_id=? AND e.request_id=?`, pairId, userId, input.request_id),
          409, 'request_conflict')
        return
      }
      if (kind === 'idea') {
        requireThat(Number.isSafeInteger(folderId) &&
          get("SELECT id FROM pair_entries WHERE pair_id=? AND id=? AND kind='folder' AND deleted=0", pairId, folderId),
          404, 'entry_missing')
      }
      run('INSERT INTO pair_entries (pair_id,author_id,request_id,kind,text,folder_id) VALUES (?,?,?,?,?,?)',
        pairId, userId, input.request_id, kind, text, folderId)
    })
  }

  route('GET', '/v1/pair/content', request => {
    const { user_id } = authenticate(request)
    const pairId = activePair(user_id)?.pair_id ?? null
    if (pairId) markPresent(pairId, user_id)
    return contentState(pairId, user_id)
  })
  route('POST', '/v1/pair/content', async (request, read) => {
    const input = await read()
    const { user_id } = authenticate(request)
    const { pair_id } = requirePair(user_id)
    editContent(pair_id, user_id, input)
    return contentState(pair_id, user_id)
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
    const kind = query.get('kind')
    const name = shortText(query.get('name'), 160)
    const text = (query.get('caption') ?? '').trim()
    const mime = query.get('mime') ?? ''
    const size = Number(query.get('size'))
    const requestId = query.get('request_id') ?? ''
    requireThat(Number.isSafeInteger(size) && size > 0 && size <= attachmentLimit, 413, 'file_too_large')
    requireThat(text.length <= 500 && name !== '.' && name !== '..' && !/[\/\\\u0000-\u001f]/u.test(name) &&
      /^[a-z0-9][a-z0-9.+-]{0,62}\/[a-z0-9][a-z0-9.+_-]{0,126}$/.test(mime) &&
      (kind === 'document' || (kind === 'photo' && mime.startsWith('image/')) ||
        (kind === 'video' && mime.startsWith('video/')) || (kind === 'voice' && mime === 'audio/mp4')),
    400, 'invalid_attachment')
    requireThat(/^[a-zA-Z0-9-]{16,64}$/.test(requestId), 400, 'invalid_request_id')
    limit('attachments:' + user_id, 12, minute)
    requireThat(uploading.size < 2 && !uploading.has(user_id), 429, 'upload_in_progress')
    uploading.add(user_id)
    try {
      const chunks = await readAttachment(body, size)
      attachmentPair(request, pair_id)
      transaction(() => {
        const previous = get(`SELECT e.id, e.text, a.kind, a.name, a.mime, a.size
          FROM pair_entries e LEFT JOIN chat_attachments a ON a.entry_id=e.id
          WHERE e.pair_id=? AND e.author_id=? AND e.request_id=?`, pair_id, user_id, requestId)
        if (previous) {
          requireThat(previous.text === text && previous.kind === kind && previous.name === name &&
            previous.mime === mime && previous.size === size, 409, 'request_conflict')
          return
        }
        const { used } = get(`SELECT COALESCE(SUM(a.size), 0) AS used FROM chat_attachments a
          JOIN pair_entries e ON e.id=a.entry_id WHERE e.pair_id=?`, pair_id)
        requireThat(used + size <= attachmentBudget, 409, 'attachment_storage_full')
        const { id } = get(`INSERT INTO pair_entries (pair_id,author_id,request_id,kind,text)
          VALUES (?,?,?,'message',?) RETURNING id`, pair_id, user_id, requestId, text)
        run('INSERT INTO chat_attachments VALUES (?,?,?,?,?)', id, kind, name, mime, size)
        chunks.forEach((bytes, part) => run('INSERT INTO chat_attachment_chunks VALUES (?,?,?)',
          id, part, bytes.buffer))
      })
      return contentState(pair_id, user_id)
    } finally {
      uploading.delete(user_id)
    }
  }

  function downloadAttachment(request, query) {
    const { pair_id } = attachmentPair(request, query.get('pair_id'))
    const id = Number(query.get('id'))
    requireThat(Number.isSafeInteger(id) && id > 0, 400, 'invalid_attachment')
    const attachment = get(`SELECT a.size FROM chat_attachments a JOIN pair_entries e ON e.id=a.entry_id
      WHERE e.pair_id=? AND e.id=? AND e.deleted=0`, pair_id, id)
    requireThat(attachment, 404, 'entry_missing')
    let part = 0
    return new Response(new ReadableStream({
      pull(controller) {
        const chunk = get('SELECT bytes FROM chat_attachment_chunks WHERE entry_id=? AND part=?', id, part++)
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
    const point = get('SELECT * FROM latest_locations WHERE pair_id = ? AND user_id = ? AND expires_at > ?',
      pairId, userId, now())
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
    return {
      pair: {
        id: pair.pair_id,
        partner: get('SELECT id, name, avatar_url FROM users WHERE id = ?', pair.partner_id)
      },
      location_sharing: Boolean(get('SELECT 1 FROM location_settings WHERE pair_id = ? AND user_id = ?',
        pair.pair_id, user_id)),
      partner_location: locationStatus(pair.pair_id, pair.partner_id)
    }
  })

  route('PATCH', '/v1/me/location-sharing', async (request, read) => {
    const { enabled } = await read()
    requireThat(typeof enabled === 'boolean', 400, 'invalid_enabled')
    return setSharing(authenticate(request).user_id, enabled)
  })

  function setSharing(user_id, enabled) {
    const { pair_id, partner_id } = requirePair(user_id)
    if (enabled) {
      const result = run(`
        INSERT INTO location_settings (pair_id, user_id, enabled_at) VALUES (?, ?, ?)
        ON CONFLICT(pair_id, user_id) DO NOTHING
      `, pair_id, user_id, now())
      if (result.changes) notify(partner_id, pair_id, { type: 'location.sharing_enabled' })
    } else {
      transaction(() => {
        run('DELETE FROM latest_locations WHERE pair_id = ? AND user_id = ?', pair_id, user_id)
        run('DELETE FROM location_settings WHERE pair_id = ? AND user_id = ?', pair_id, user_id)
      })
      notify(partner_id, pair_id, { type: 'location.hidden', reason: 'sharing_disabled' })
    }
    return { enabled }
  }

  function saveLocation(userId, input, socketPairId) {
    const { pair_id, partner_id } = requirePair(userId)
    if (socketPairId !== undefined) requireThat(socketPairId === pair_id, 403, 'pair_changed')
    const { lat, lon, accuracy_m, captured_at, pair_id: inputPairId } = input
    requireThat(inputPairId === undefined || inputPairId === pair_id, 409, 'pair_changed')
    requireThat(Number.isFinite(lat) && lat >= -90 && lat <= 90 &&
      Number.isFinite(lon) && lon >= -180 && lon <= 180 &&
      Number.isFinite(accuracy_m) && accuracy_m >= 0, 400, 'invalid_location')
    const time = now()
    const captured = typeof captured_at === 'string' &&
      /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d{1,3})?Z$/.test(captured_at)
      ? Date.parse(captured_at) : NaN
    requireThat(Number.isFinite(captured) && captured <= time + minute, 400, 'invalid_captured_at')
    const setting = get('SELECT * FROM location_settings WHERE pair_id = ? AND user_id = ?', pair_id, userId)
    requireThat(setting, 403, 'sharing_disabled')
    const expires = Math.min(time, captured) + locationTtl
    if (expires <= time || captured < setting.enabled_at || captured <= (setting.last_captured_at ?? -Infinity)) {
      return { accepted: false }
    }
    const point = { lat, lon, accuracy_m, captured_at: captured, received_at: time, expires_at: expires }
    transaction(() => {
      run('INSERT OR REPLACE INTO latest_locations VALUES (?, ?, ?, ?, ?, ?, ?, ?)',
        pair_id, userId, lat, lon, accuracy_m, captured, time, expires)
      run('UPDATE location_settings SET last_captured_at = ? WHERE pair_id = ? AND user_id = ?',
        captured, pair_id, userId)
    })
    notify(partner_id, pair_id, { type: 'location.updated', location: locationFields(point) })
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
    const expired = all('DELETE FROM latest_locations WHERE expires_at <= ? RETURNING pair_id, user_id', time)
    for (const point of expired) {
      const pair = activePair(point.user_id)
      if (pair?.pair_id === point.pair_id) {
        notify(pair.partner_id, pair.pair_id, { type: 'location.hidden', reason: 'expired' })
      }
    }
  }

  function expireSessions() {
    const time = now()
    for (const demo of all('SELECT pair_id FROM demo_sessions WHERE expires_at <= ?', time)) endPair(demo.pair_id)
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

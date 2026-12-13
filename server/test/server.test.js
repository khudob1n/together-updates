import assert from 'node:assert/strict'
import { once } from 'node:events'
import test from 'node:test'
import WebSocket from 'ws'
import { createApp } from '../src/app.js'
import { nextTaskDeadline, taskPlan } from '../src/task-planning.js'

async function fixture(t, startCall) {
  let time = Date.parse('2026-01-01T00:00:00.000Z')
  const codes = new Map()
  const app = createApp({
    databasePath: ':memory:',
    otpSecret: 'test-secret',
    startCall,
    phoneIdSecret: 'x'.repeat(32),
    locationTtl: 10_000,
    sweepInterval: 10,
    now: () => time,
    sendCode: async (email, code) => codes.set(email, code)
  })
  t.after(() => app.close())
  app.server.listen(0, '127.0.0.1')
  await once(app.server, 'listening')
  const address = '127.0.0.1:' + app.server.address().port

  async function api(method, path, input, account, expected = 200, requestHeaders = {}) {
    const headers = { ...requestHeaders }
    if (account) headers.Authorization = 'Bearer ' + account.access_token
    if (input !== undefined) headers['Content-Type'] = 'application/json'
    const response = await fetch('http://' + address + '/v1' + path, {
      method, headers, body: JSON.stringify(input)
    })
    const payload = await response.json()
    assert.equal(response.status, expected, JSON.stringify(payload))
    return payload
  }

  async function login(email) {
    await api('POST', '/auth/start', { email })
    const credentials = { email, code: codes.get(email), device_name: 'Тестовый телефон' }
    const account = await api('POST', '/auth/verify', credentials)
    await api('POST', '/auth/verify', credentials, null, 401)
    return account
  }

  function connect(account) {
    const socket = new WebSocket('ws://' + address + '/v1/ws', {
      headers: { Authorization: 'Bearer ' + account.access_token }
    })
    const buffer = []
    const readers = []
    socket.on('message', raw => {
      const event = JSON.parse(raw.toString())
      if (readers.length) readers.shift()(event)
      else buffer.push(event)
    })
    return {
      socket,
      next: () => buffer.length ? Promise.resolve(buffer.shift()) : new Promise(resolve => readers.push(resolve)),
      publish: (request_id, location) => socket.send(JSON.stringify({ type: 'location.publish', request_id, location })),
      closed: once(socket, 'close')
    }
  }

  return { address, api, login, connect, advance: amount => { time += amount }, utc: () => new Date(time).toISOString() }
}

test('a verified call creates one private identity and a subsequent call signs back in', async t => {
  const { api, advance } = await fixture(t, async digits => {
    assert.equal(digits, '79995551122')
    return '0012'
  })
  const phone = '+79995551122'
  const start = () => api('POST', '/auth/phone/start', { phone })
  const first = await start()
  assert.deepEqual(Object.keys(first).sort(), ['challenge', 'expires_in', 'resend_after'])
  const profile = { name: 'Ира', gender: 'female', birth_date: '2000-02-29' }
  const register = (registration_token, status) =>
    api('POST', '/auth/phone/register', { ...profile, registration_token }, null, status)
  const verify = (challenge, status) =>
    api('POST', '/auth/phone/verify', { challenge, code: '0012' }, null, status)
  await register(first.challenge, 400)
  const pending = await verify(first.challenge)
  assert.equal(pending.state, 'registration_required')
  await verify(first.challenge, 400)
  const account = await register(pending.registration_token)
  await register(pending.registration_token, 400)
  assert.match(account.user.email, /^[0-9a-f]{64}@phone\.together\.invalid$/)
  assert.equal((await api('GET', '/me', undefined, account)).user.name, profile.name)
  await api('POST', '/auth/start', { email: account.user.email }, null, 403)
  advance(60_000)
  const login = await verify((await start()).challenge)
  assert.equal(login.state, 'complete')
  assert.equal(login.user.id, account.user.id)
})

test('calls enforce cooldowns, expiry, replacement, attempt limits and reject provider test numbers', async t => {
  let calls = 0
  const { api, advance } = await fixture(t, async () => { calls++; return '0123' })
  const start = (status, phone = '+79995551122') => api('POST', '/auth/phone/start', { phone }, null, status)
  const verify = (challenge, code, status) => api('POST', '/auth/phone/verify', { challenge, code }, null, status)
  await start(400, '+79000000001')
  await start(400, '+79000000002')
  const first = await start()
  await start(429)
  assert.equal(calls, 1)
  advance(60_000)
  const second = await start()
  await verify(first.challenge, '0123', 400)
  for (let attempt = 1; attempt <= 5; attempt++) await verify(second.challenge, '1234', attempt === 5 ? 429 : 400)
  await verify(second.challenge, '0123', 400)
  advance(60_000)
  const last = await start()
  advance(300_000)
  await verify(last.challenge, '0123', 400)
})

test('read receipts advance only for incoming messages in the current pair', { timeout: 5000 }, async t => {
  const { api, login } = await fixture(t)
  const sender = await login('sender@example.test')
  const reader = await login('reader@example.test')
  const outsider = await login('outsider@example.test')
  const { token } = await api('POST', '/pair/invites', undefined, sender)
  const { pair_id } = await api('POST', '/pair/invites/accept', { token }, reader)
  const send = (text, request_id) => api('POST', '/pair/content', { pair_id, action: 'message.add', text, request_id }, sender)
  await send('Первое', 'read-receipt-entry-1')
  const { messages } = await send('Второе', 'read-receipt-entry-2')
  const read = (account, id, status = 200) =>
    api('POST', '/pair/content', { pair_id, action: 'message.read', id }, account, status)
  assert.equal((await api('GET', '/pair/content', undefined, sender)).partner_read_through, 0)
  await read(outsider, messages[1].id, 409)
  await read(sender, messages[1].id, 404)
  await read(reader, messages[1].id + 1, 404)
  assert.equal((await read(reader, messages[1].id)).read_through, messages[1].id)
  assert.equal((await read(reader, messages[0].id)).read_through, messages[1].id)
  const sent = await api('GET', '/pair/content', undefined, sender)
  assert.equal(sent.partner_read_through, messages[1].id)
  assert.equal(sent.read_through, 0)
  await api('DELETE', '/pair/membership', undefined, reader)
  assert.equal((await api('GET', '/pair/content', undefined, sender)).partner_read_through, 0)
})

test('cached chat polls omit unchanged history and append only when the old prefix still matches', { timeout: 5000 }, async t => {
  const { api, login } = await fixture(t)
  const author = await login('cache-author@example.test')
  const reader = await login('cache-reader@example.test')
  const { token } = await api('POST', '/pair/invites', undefined, author)
  const { pair_id } = await api('POST', '/pair/invites/accept', { token }, reader)
  const list = (account, cursor) =>
    api('GET', '/pair/content', undefined, account, 200, cursor && { 'X-Together-Chat-Version': cursor })
  const command = (account, action, fields) => api('POST', '/pair/content', { pair_id, action, ...fields }, account)
  const empty = await list(reader)
  assert.deepEqual(empty.messages, [])
  assert.match(empty.chat_version, /^[a-f0-9]{64}$/)
  assert.equal((await list(reader, '0:' + empty.chat_version)).messages, undefined)

  await command(author, 'message.add', { text: 'первое', request_id: 'cached-chat-first-message' })
  const first = await list(reader, '0:' + empty.chat_version)
  assert.equal(first.messages, undefined)
  assert.equal(first.chat_base_version, empty.chat_version)
  assert.equal(first.messages_append.length, 1)
  const firstId = first.messages_append[0].id
  const cursor = firstId + ':' + first.chat_version
  const unchanged = await list(reader, cursor)
  assert.equal(unchanged.messages, undefined)
  assert.equal(unchanged.messages_append, undefined)
  assert(Array.isArray(unchanged.tasks))
  assert.equal((await list(author, cursor)).messages.length, 1)

  const postReceipt = await command(reader, 'message.read', { id: firstId })
  assert.equal(postReceipt.messages.length, 1)
  assert.equal(postReceipt.chat_version, first.chat_version)
  assert.equal((await list(reader, cursor)).read_through, firstId)
  await command(author, 'message.add', { text: 'второе', request_id: 'cached-chat-second-message' })
  const second = await list(reader, cursor)
  assert.deepEqual(second.messages_append.map(m => m.text), ['второе'])
  assert.equal(second.chat_base_version, first.chat_version)

  await command(author, 'message.edit', { id: firstId, text: 'изменённое' })
  const edited = await list(reader, cursor)
  assert.deepEqual(edited.messages.map(m => m.text), ['изменённое', 'второе'])
  const currentCursor = edited.messages[1].id + ':' + edited.chat_version
  await command(author, 'message.delete', { id: firstId })
  const deleted = await list(reader, currentCursor)
  assert.deepEqual(deleted.messages.map(m => m.text), ['второе'])
  assert.equal(deleted.messages_append, undefined)
})

test('paired tasks preserve authorship, deadlines and completion across edits and retries', { timeout: 5000 }, async t => {
  const { api, login, advance, utc } = await fixture(t)
  const author = await login('task-author@example.test')
  const partner = await login('task-partner@example.test')
  const outsider = await login('task-outsider@example.test')
  await api('PATCH', '/me', { name: 'Женя' }, author)
  await api('PATCH', '/me', { name: 'Саша' }, partner)
  const { token } = await api('POST', '/pair/invites', undefined, author)
  const { pair_id } = await api('POST', '/pair/invites/accept', { token }, partner)
  const change = (account, action, fields, status) =>
    api('POST', '/pair/content', { pair_id, action, ...fields }, account, status)
  const create = { request_id: 'pair-task-create-0001', text: 'забрать заказ', note: 'после работы',
    due_day: '2026-01-02', assignee: 'partner' }
  const createdAt = Date.parse(utc())
  const [task] = (await change(author, 'task.add', create)).tasks
  assert.equal(task.created_at_ms, createdAt)
  assert.equal(task.author, 'Женя')
  assert.equal(task.assignee, 'partner')
  const [incoming] = (await api('GET', '/pair/content', undefined, partner)).tasks
  assert.equal(incoming.author, task.author)
  assert.equal(incoming.assignee, 'me')
  assert.equal(incoming.note, 'после работы')
  assert.equal(incoming.due_day, '2026-01-02')
  await change(outsider, 'task.edit', { id: task.id }, 409)
  await change(author, 'task.add', { ...create, due_day: '2026-02-31' }, 400)
  await change(author, 'task.add', { ...create, assignee: 'unknown' }, 400)
  await change(author, 'task.add', { ...create, due_at_ms: createdAt }, 400)

  const deadline = createdAt + 3_600_000
  const edit = { id: task.id, revision: task.revision, text: 'забрать продукты', due_at_ms: deadline, assignee: 'me' }
  await change(partner, 'task.edit', edit)
  await change(partner, 'task.edit', edit) // Retrying a successful update keeps the same revision.
  await change(author, 'task.edit', { ...edit, text: 'другая задача' }, 409)
  const [edited] = (await change(author, 'task.add', create)).tasks
  assert.equal(edited.author, task.author)
  assert.equal(edited.created_at_ms, createdAt)
  assert.equal(edited.text, edit.text)
  assert.equal(edited.due_day, null)
  assert.equal(edited.due_at_ms, deadline)
  assert.equal(edited.revision, 1)

  advance(5_000)
  await change(partner, 'task.set', { id: task.id, done: true })
  const [done] = (await change(author, 'task.set', { id: task.id, done: true })).tasks
  assert.equal(done.completed_at_ms, Date.parse(utc()))
  assert.equal(done.completed_by, 'Саша')
  const [reopened] = (await change(author, 'task.set', { id: task.id, done: false })).tasks
  assert.equal(reopened.completed_at_ms, null)
  assert.equal(reopened.completed_by, null)
  assert.deepEqual((await change(partner, 'task.delete', { id: task.id })).tasks, [])
  assert.deepEqual((await change(author, 'task.add', create)).tasks, [])
  const [legacy] = (await change(author, 'task.add', { request_id: 'pair-task-create-0002', text: 'позвонить' })).tasks
  assert.equal(legacy.assignee, 'any')
  assert.equal(legacy.due_at_ms, null)
  assert.equal(legacy.created_at_ms, Date.parse(utc()))
  await api('DELETE', '/pair/membership', undefined, partner)
})

test('claiming and undoing a task respect the latest shared state', { timeout: 5000 }, async t => {
  const { api, login } = await fixture(t)
  const first = await login('claim-first@example.test')
  const second = await login('claim-second@example.test')
  const outsider = await login('claim-outsider@example.test')
  const { token } = await api('POST', '/pair/invites', undefined, first)
  const { pair_id } = await api('POST', '/pair/invites/accept', { token }, second)
  const change = (account, action, fields, status) =>
    api('POST', '/pair/content', { pair_id, action, ...fields }, account, status)
  const initial = await change(first, 'task.add', {
    request_id: 'pair-task-claim-0001', text: 'забрать заказ', note: 'после работы', due_day: '2026-01-02'
  })
  const [{ id, revision }] = initial.tasks
  assert.equal(initial.task_quick_actions, true)
  await change(outsider, 'task.claim', { id }, 409)
  const claimed = await change(second, 'task.claim', { id })
  assert.equal(claimed.tasks[0].assignee, 'me')
  assert.equal(claimed.tasks[0].note, 'после работы')
  assert.equal(claimed.tasks[0].due_day, '2026-01-02')
  assert.equal(claimed.tasks[0].revision, revision + 1)
  assert.equal((await change(second, 'task.claim', { id })).tasks[0].revision, revision + 1)
  assert.equal((await change(first, 'task.claim', { id }, 409)).error, 'task_already_assigned')
  assert.equal((await change(first, 'task.set', { id, revision, done: true }, 409)).error, 'task_changed')

  const completed = await change(first, 'task.set', { id, done: true, revision: revision + 1 })
  const undoRevision = completed.undo_task_revision
  assert.equal(undoRevision, completed.tasks[0].revision)
  assert.equal((await change(second, 'task.set', { id, done: true })).undo_task_revision, undefined)
  assert.equal((await change(second, 'task.claim', { id }, 409)).error, 'task_already_done')
  assert.equal((await change(second, 'task.undo', { id, revision: undoRevision }, 409)).error, 'task_undo_expired')

  const undone = await change(first, 'task.undo', { id, revision: undoRevision })
  assert.equal(undone.tasks[0].done, false)
  assert.equal(undone.tasks[0].completed_at_ms, null)
  assert.equal(undone.tasks[0].revision, undoRevision + 1)
  assert.equal((await change(first, 'task.undo', { id, revision: undoRevision })).tasks[0].revision, undoRevision + 1)
  const again = await change(first, 'task.set', { id, done: true, revision: undoRevision + 1 })
  assert.equal(again.tasks[0].done, true)
  assert.equal((await change(first, 'task.undo', { id, revision: undoRevision }, 409)).error, 'task_undo_expired')
  assert.equal((await api('GET', '/pair/content', undefined, second)).tasks[0].done, true)
})

test('shared checklist status, reminders and recurring copies survive edits and retries', { timeout: 5000 }, async t => {
  const { api, login, advance, utc } = await fixture(t)
  advance(Date.parse('2026-03-07T16:30:00Z') - Date.parse(utc()))
  const first = await login('planning-first@example.test')
  const second = await login('planning-second@example.test')
  const { token } = await api('POST', '/pair/invites', undefined, first)
  const { pair_id } = await api('POST', '/pair/invites/accept', { token }, second)
  const change = (account, action, fields, status) =>
    api('POST', '/pair/content', { pair_id, action, ...fields }, account, status)
  const firstItem = { id: 'checklist-item-0001', text: 'яблоки' }
  const secondItem = { id: 'checklist-item-0002', text: 'груши' }
  const base = {
    request_id: 'pair-task-plan-00001', text: 'купить фрукты', due_at_ms: Date.parse('2026-03-07T17:00:00Z'),
    assignee: 'partner', planning: { repeat: 'daily', reminder: 'hour', time_zone: 'America/Los_Angeles' },
    checklist: [firstItem, secondItem]
  }
  const created = await change(first, 'task.add', base)
  assert.equal(created.task_planning, true)
  assert.equal(created.tasks[0].remind_at_ms, undefined)
  const { id } = created.tasks[0]
  const assigned = (await api('GET', '/pair/content', undefined, second)).tasks[0]
  assert.equal(assigned.remind_at_ms, Date.parse('2026-03-07T16:00:00Z'))
  await change(first, 'task.check', { id, item_id: firstItem.id, done: true })
  await change(second, 'task.check', { id, item_id: secondItem.id, done: true })
  const retry = await change(first, 'task.add', base)
  assert.deepEqual(retry.tasks[0].checklist.map(item => item.done), [true, true])
  const legacyEdit = await change(first, 'task.edit', {
    id, revision: 0, text: 'фрукты на неделю', due_at_ms: base.due_at_ms, assignee: 'partner'
  })
  assert.deepEqual(legacyEdit.tasks[0].planning, base.planning)
  assert.equal(legacyEdit.tasks[0].checklist.length, 2)
  const changedItems = await change(first, 'task.edit', {
    id, revision: 1, text: 'фрукты на неделю', due_at_ms: base.due_at_ms,
    assignee: 'partner', planning: base.planning, checklist: [{ ...firstItem, text: 'зелёные яблоки' }, secondItem]
  })
  assert.equal(changedItems.tasks[0].checklist[0].done, true)
  const complete = await change(second, 'task.set', { id, done: true, revision: 2 })
  assert.equal(complete.tasks.length, 2)
  const [, next] = complete.tasks
  assert.equal(next.due_at_ms, Date.parse('2026-03-08T16:00:00Z'))
  assert.equal(next.remind_at_ms, Date.parse('2026-03-08T15:00:00Z'))
  assert.deepEqual(next.checklist.map(item => item.done), [false, false])
  assert.equal(complete.tasks[0].remind_at_ms, undefined)
  assert.equal((await change(second,'task.set',{id, done:true, revision:2})).tasks.length, 2)
  const undo = await change(second, 'task.undo', { id, revision: complete.undo_task_revision })
  assert.equal(undo.tasks.length, 1)
  assert.equal(undo.tasks[0].done, false)
  const again = await change(second,'task.set',{id, done:true, revision:undo.tasks[0].revision})
  const successor = again.tasks[1]
  await change(first,'task.check',{id:successor.id, item_id:firstItem.id, done:true})
  const refused = await change(second, 'task.undo', {id, revision:again.undo_task_revision}, 409)
  assert.equal(refused.error, 'next_task_changed')
  const view = await api('GET','/pair/content',undefined,first)
  assert.equal(view.tasks[0].done, true)
  assert.equal(view.tasks[1].checklist[0].done, true)
  await change(first,'task.add',{request_id:'pair-task-plan-00002',text:'без срока',planning:base.planning},400)
  await api('DELETE', '/pair/membership', undefined, first)
})

test('monthly series keeps its day after a shorter month and skips missed dates', () => {
  const plan = taskPlan({ repeat:'monthly', reminder:'previous_evening', time_zone:'America/Los_Angeles' }, '2026-01-31', null)
  const first = nextTaskDeadline({ ...plan, due_day:'2026-01-31', due_at_ms:null }, Date.parse('2026-01-31T20:00:00Z'))
  assert.equal(first.dueDay, '2026-02-28')
  assert.equal(first.remindAt, Date.parse('2026-02-28T03:00:00Z'))
  const following = nextTaskDeadline({ ...plan, due_day:first.dueDay, due_at_ms:null }, Date.parse('2026-02-28T20:00:00Z'))
  assert.equal(following.dueDay, '2026-03-31')
  const late = nextTaskDeadline({ ...plan, due_day:first.dueDay, due_at_ms:null }, Date.parse('2026-05-01T18:00:00Z'))
  assert.equal(late.dueDay, '2026-05-31')
})

test('a photo album is received once with one caption and ordered downloads', { timeout: 5000 }, async t => {
  const { address, api, login } = await fixture(t)
  const author = await login('author@example.test')
  const partner = await login('partner@example.test')
  const { token } = await api('POST', '/pair/invites', undefined, author)
  const { pair_id } = await api('POST', '/pair/invites/accept', { token }, partner)
  const url = new URL('/v1/pair/chat/attachment', 'http://' + address)
  const photos = [Buffer.alloc(512 * 1024 + 7, 42), Buffer.from([8, 9, 10])]
  const manifest = photos.map((photo, position) => ({
    name: 'фото-' + (position + 1) + '.jpg', mime: 'image/jpeg', size: photo.length,
  }))
  const encoded = Buffer.from(JSON.stringify(manifest))
  const body = Buffer.concat([encoded, ...photos])
  const caption = 'общая подпись'
  function upload(requestId, data) {
    const metadata = new URLSearchParams({
      pair_id, request_id: requestId, caption, album_manifest_size: encoded.length,
    })
    return fetch(url, {
      method: 'PUT',
      headers: { Authorization: 'Bearer ' + author.access_token, 'X-Together-Attachment': metadata.toString() },
      body: data,
    })
  }
  const malformed = await upload('album-incomplete-1', body.subarray(0, -1))
  assert.equal(malformed.status, 400)
  assert.deepEqual((await api('GET', '/pair/content', undefined, partner)).messages, [])
  const first = await upload('album-complete-1', body)
  assert.equal(first.status, 200)
  const { uploaded_message_id: id } = await first.json()
  const retry = await upload('album-complete-1', body)
  assert.equal(retry.status, 200)
  assert.equal((await retry.json()).uploaded_message_id, id)
  const { messages } = await api('GET', '/pair/content', undefined, partner)
  assert.equal(messages.length, 1)
  assert.equal(messages[0].caption, caption)
  assert.equal(messages[0].id, id)
  assert.deepEqual(messages[0].photos, manifest.map(photo => ({ kind: 'photo', ...photo })))
  for (const [position, photo] of photos.entries()) {
    url.search = new URLSearchParams({ pair_id, id })
    if (position) url.searchParams.set('position', position)
    const response = await fetch(url, { headers: { Authorization: 'Bearer ' + partner.access_token } })
    assert.equal(response.status, 200)
    assert.deepEqual(Buffer.from(await response.arrayBuffer()), photo)
  }
})

test('message replies, edits and deletion follow membership and authorship', { timeout: 5000 }, async t => {
  const { api, login } = await fixture(t)
  const author = await login('writer@example.test')
  const partner = await login('reader@example.test')
  const { token } = await api('POST', '/pair/invites', undefined, author)
  const { pair_id } = await api('POST', '/pair/invites/accept', { token }, partner)
  const change = (account, action, fields, expected) =>
    api('POST', '/pair/content', { pair_id, action, ...fields }, account, expected)
  const original = await change(author, 'message.add', { text: 'первое', request_id: 'text-message-001' })
  const id = original.messages[0].id
  const reply = await change(partner, 'message.add', { text: 'ответ', request_id: 'text-message-002', reply_to: id })
  assert.equal(reply.messages[1].reply_to, id)
  await change(partner, 'message.edit', { id, text: 'чужая правка' }, 403)
  const edit = await change(author, 'message.edit', { id, text: 'исправлено' })
  assert.equal(edit.messages[0].text, 'исправлено')
  assert.equal(typeof edit.messages[0].edited_at_ms, 'number')
  await change(partner, 'message.delete', { id }, 403)
  await change(partner, 'message.hide', { id })
  const hidden = await change(partner, 'message.hide', { id })
  assert.equal(hidden.messages.length, 1)
  assert.equal((await api('GET', '/pair/content', undefined, author)).messages.length, 2)
  const removed = await change(author, 'message.delete', { id })
  assert.equal(removed.messages.length, 1)
  assert.equal(removed.messages[0].reply_to, id)
  await change(partner, 'message.add', { text: 'поздно', request_id: 'text-message-003', reply_to: id }, 404)
})

test('pickup and money requests are shared chat cards with validated and retry-safe data', { timeout: 5000 }, async t => {
  const { api, login } = await fixture(t)
  const sender = await login('requests-sender@example.test')
  const partner = await login('requests-partner@example.test')
  const outsider = await login('requests-outsider@example.test')
  const { token } = await api('POST', '/pair/invites', undefined, sender)
  const { pair_id } = await api('POST', '/pair/invites/accept', { token }, partner)
  const change = (account, action, fields, status) =>
    api('POST', '/pair/content', { pair_id, action, ...fields }, account, status)
  const send = (request, request_id, status) => change(sender, 'message.request.add', { request, request_id }, status)

  const pickup = {
    kind: 'pickup', address: 'Главный вход', latitude: 55.75, longitude: 37.63, note: 'жду у выхода'
  }
  const sent = await send(pickup, 'request-pickup-0001')
  const [message] = sent.messages
  assert.equal(sent.chat_requests, true)
  assert.deepEqual(message.request, pickup)
  assert.match(message.text, /Главный вход/)
  assert.equal((await send(pickup, 'request-pickup-0001')).messages.length, 1)
  await send({ ...pickup, longitude: 37.65 }, 'request-pickup-0001', 409)
  await send({ ...pickup, latitude: null }, 'request-pickup-bad1', 400)
  await send({ kind: 'pickup' }, 'request-pickup-bad2', 400)

  const money = { kind: 'money', amount_minor: 143599, currency: 'RUB', note: 'на продукты' }
  await send(money, 'request-money-00001')
  await send({ ...money, amount_minor: -10 }, 'request-money-bad01', 400)
  await send({ ...money, currency: 'BAD' }, 'request-money-bad02', 400)
  const received = await api('GET', '/pair/content', undefined, partner)
  assert.deepEqual(received.messages.map(item => item.request), [pickup, money])
  assert.match(received.messages[1].text, /1435,99 RUB/)
  assert.equal(received.messages[0].mine, false)
  assert.deepEqual((await api('GET', '/pair/content', undefined, outsider)).messages, [])
  await change(sender, 'message.edit', { id: message.id, text: 'правка карточки' }, 400)
  await change(partner, 'message.delete', { id: message.id }, 403)
  await change(sender, 'message.delete', { id: message.id })
  assert.deepEqual((await api('GET', '/pair/content', undefined, partner)).messages.map(item => item.request), [money])
})

test('pair lifecycle, sharing consent, REST and WebSocket, TTL and membership revocation', { timeout: 5000 }, async t => {
  const { api, login, connect, advance, utc } = await fixture(t)
  const a = await login('a@example.test')
  const b = await login('b@example.test')
  const c = await login('c@example.test')
  assert.deepEqual(await api('GET', '/pair/state', undefined, a), { pair: null })

  const { token } = await api('POST', '/pair/invites', undefined, a)
  await api('POST', '/pair/invites/accept', { token }, a, 409)
  const { pair_id } = await api('POST', '/pair/invites/accept', { token }, b)
  await api('POST', '/pair/invites/accept', { token }, c, 404)
  await api('GET', '/pair/location', undefined, c, 409)

  const aSocket = connect(a)
  const bSocket = connect(b)
  assert.deepEqual(await aSocket.next(), { type: 'ready', pair_id })
  assert.equal((await bSocket.next()).type, 'ready')
  const point = { lat: 45, lon: 39, accuracy_m: 5, captured_at: utc() }
  assert.equal((await api('GET', '/pair/location', undefined, a)).status, 'not_sharing')
  await api('PUT', '/me/location', point, b, 403)
  bSocket.publish('disabled', point)
  assert.equal((await bSocket.next()).error, 'sharing_disabled')

  await api('PATCH', '/me/location-sharing', { enabled: true }, b)
  assert.equal((await aSocket.next()).type, 'location.sharing_enabled')
  bSocket.publish('first', point)
  assert.deepEqual(await bSocket.next(), { type: 'location.ack', request_id: 'first', accepted: true })
  const event = await aSocket.next()
  assert.equal(event.type, 'location.updated')
  assert.equal(event.location.lat, point.lat)
  assert.equal(event.location.received_at, utc())
  assert.deepEqual((await api('GET', '/pair/state', undefined, a)).partner_location.location, event.location)

  await api('PUT', '/me/location', { ...point, lat: 46 }, b).then(result => assert.equal(result.accepted, false))
  advance(1000)
  const nextPoint = { ...point, captured_at: utc(), lat: 46 }
  assert.equal((await api('PUT', '/me/location', nextPoint, b)).accepted, true)
  assert.equal((await aSocket.next()).location.lat, 46)
  await api('PATCH', '/me/location-sharing', { enabled: false }, b)
  assert.equal((await aSocket.next()).reason, 'sharing_disabled')
  assert.deepEqual(await api('GET', '/pair/location', undefined, a), { status: 'not_sharing' })
  await api('PUT', '/me/location', nextPoint, b, 403)

  advance(1000)
  await api('PATCH', '/me/location-sharing', { enabled: true }, b)
  assert.equal((await aSocket.next()).type, 'location.sharing_enabled')
  assert.equal((await api('PUT', '/me/location', nextPoint, b)).accepted, false)
  assert.equal((await api('PUT', '/me/location', { ...point, captured_at: utc() }, b)).accepted, true)
  assert.equal((await aSocket.next()).type, 'location.updated')
  advance(10_001)
  assert.equal((await aSocket.next()).reason, 'expired')
  assert.deepEqual(await api('GET', '/pair/location', undefined, a), { status: 'no_data' })

  await api('DELETE', '/pair/membership', undefined, a)
  assert.equal((await aSocket.next()).type, 'pair.ended')
  assert.equal((await bSocket.next()).type, 'pair.ended')
  assert.equal((await aSocket.closed)[0], 4003)
  assert.equal((await bSocket.closed)[0], 4003)
  await api('GET', '/pair/location', undefined, a, 409)

  const freshInvite = await api('POST', '/pair/invites', undefined, b)
  await api('POST', '/pair/invites/accept', { token: freshInvite.token }, c)
  assert.equal((await api('GET', '/pair/state', undefined, b)).location_sharing, false)
  assert.deepEqual(await api('GET', '/pair/location', undefined, c), { status: 'not_sharing' })
  await api('PUT', '/me/location', { ...point, captured_at: utc(), pair_id }, b, 409)
})

test('location activity uses an area across expired fixes and clears when sharing stops', { timeout: 5000 }, async t => {
  const { api, login, advance, utc } = await fixture(t)
  const owner = await login('map-owner@example.test')
  const partner = await login('map-partner@example.test')
  const { token } = await api('POST', '/pair/invites', undefined, owner)
  const { pair_id } = await api('POST', '/pair/invites/accept', { token }, partner)
  const share = enabled => api('PATCH', '/me/location-sharing', { pair_id, enabled }, owner)
  const location = async () => (await api('GET', '/pair/location', undefined, partner)).location
  const publish = (point = {}, status = 200) =>
    api('PUT', '/me/location', { pair_id, lat: 45, lon: 39, accuracy_m: 5, captured_at: utc(), ...point }, owner, status)
  const arrived = utc()
  await share(true)
  await publish({ battery_percent: 18 })
  assert.equal((await location()).area_since, arrived)
  assert.equal((await location()).battery_percent, 18)
  assert.equal((await api('GET', '/pair/state', undefined, owner)).my_location.location.area_since, arrived)

  advance(5_000)
  await publish({ lat: 45.0006, speed_mps: 0, battery_percent: 80 })
  assert.equal((await location()).area_since, arrived)
  assert.equal((await location()).battery_percent, undefined)
  advance(60_000)
  assert.equal(await location(), undefined)
  await publish({ lat: 45.0008 })
  assert.equal((await location()).area_since, arrived)

  advance(5_000)
  await publish({ lat: 45.003, speed_mps: 8.5 })
  const movedAt = utc()
  assert.equal((await location()).area_since, movedAt)
  assert.equal((await location()).speed_mps, 8.5)
  advance(5_000)
  await publish({ lat: 47, accuracy_m: 500 })
  assert.equal((await location()).area_since, undefined)
  advance(5_000)
  await publish({ lat: 45.0031 })
  assert.equal((await location()).area_since, movedAt)
  await publish({ speed_mps: -1 }, 400)
  await publish({ battery_percent: 101 }, 400)

  await share(false)
  assert.deepEqual(await api('GET', '/pair/location', undefined, partner), { status: 'not_sharing' })
  advance(5_000)
  await share(true)
  await publish({ lat: 45.0031 })
  assert.equal((await location()).area_since, utc())
  advance(86_400_001)
  await publish({ lat: 45.0031 })
  assert.equal((await location()).area_since, utc())
})

test('home stays depend on fresh fixes, home is private and battery sharing is revocable', { timeout: 5000 }, async t => {
  const { api, login, advance, utc } = await fixture(t)
  const owner = await login('home-owner@example.test')
  const partner = await login('home-partner@example.test')
  const { token } = await api('POST', '/pair/invites', undefined, owner)
  const { pair_id } = await api('POST', '/pair/invites/accept', { token }, partner)
  const settings = (data, status = 200) => api('PATCH', '/me/map-settings', { pair_id, ...data }, owner, status)
  const state = user => api('GET', '/pair/state', undefined, user)
  const location = async () => (await state(partner)).partner_location.location
  const publish = (data = {}) => api('PUT', '/me/location', {
    pair_id, lat: 45, lon: 39, accuracy_m: 5, captured_at: utc(), speed_mps: 0, battery_percent: 74, ...data
  }, owner)
  const home = { lat: 45.0002, lon: 39 }
  await settings({ home: { lat: 95, lon: 39 } }, 400)
  await settings({ pair_id: 'other', home }, 409)
  await settings({ share_battery: true }, 403)
  await settings({ home })
  assert.deepEqual((await state(owner)).my_home, home)
  assert.equal((await state(owner)).location_sharing, false)
  assert.equal((await state(partner)).my_home, null)
  await api('PATCH', '/me/location-sharing', { pair_id, enabled: true, share_battery: true }, owner)
  const arrival = utc()
  await publish()
  assert.equal((await location()).home_since, arrival)
  assert.equal((await location()).home_lat, undefined)
  assert.equal((await location()).battery_percent, 74)
  await settings({ share_battery: false })
  assert.equal((await location()).battery_percent, undefined)
  advance(5_000)
  await publish({ battery_percent: 13 })
  assert.equal((await location()).battery_percent, undefined)
  assert.equal((await location()).home_since, arrival)
  for (const point of [{ speed_mps: 14 }, { accuracy_m: 101 }, { lat: 45.004 }]) {
    advance(2_000)
    await publish(point)
    assert.equal((await location()).home_since, undefined)
    advance(2_000)
    await publish()
    assert.equal((await location()).home_since, utc())
  }
  advance(10_001)
  await publish()
  assert.equal((await location()).home_since, utc())
  await settings({ home: null })
  assert.equal((await location()).home_since, undefined)
  await api('PATCH', '/me/location-sharing', { pair_id, enabled: false }, owner)
  assert.equal((await state(owner)).share_battery, false)
  assert.equal(await location(), undefined)
})

test('only the same home watch can reconnect a stay after a point expires', { timeout: 5000 }, async t => {
  const { api, login, advance, utc } = await fixture(t)
  const owner = await login('watch-owner@example.test')
  const partner = await login('watch-partner@example.test')
  const { token } = await api('POST', '/pair/invites', undefined, owner)
  const { pair_id } = await api('POST', '/pair/invites/accept', { token }, partner)
  const share = enabled => api('PATCH', '/me/location-sharing', { pair_id, enabled }, owner)
  const home = { lat: 45, lon: 39 }
  const setHome = () => api('PATCH', '/me/map-settings', { pair_id, home }, owner)
  await setHome()
  const { sharing_since } = await share(true)
  let watch_id = '29a8746d-793f-4199-ac39-a4e70599cb2e'
  const publish = (data = {}, status = 200) => api('PUT', '/me/location', {
    pair_id, ...home, accuracy_m: 25, captured_at: utc(), speed_mps: 0, watch_id, sharing_since, ...data
  }, owner, status)
  const location = async () => (await api('GET', '/pair/location', undefined, partner)).location
  const arrived = utc()
  await publish()
  assert.equal((await location()).home_monitored, true)
  assert.equal((await location()).watch_id, undefined)
  advance(60_000)
  assert.equal(await location(), undefined)
  await publish()
  assert.equal((await location()).home_since, arrived)
  advance(60_000)
  watch_id = '9c580b4d-db60-4d03-9056-65a0e61eab98'
  await publish()
  assert.equal((await location()).home_since, utc())
  advance(60_000)
  await publish({ lat: 45.006 })
  assert.equal((await location()).home_since, undefined)
  advance(60_000)
  await publish()
  assert.equal((await location()).home_since, utc())
  advance(60_000)
  await setHome()
  await publish()
  assert.equal((await location()).home_since, utc())
  advance(12 * 60 * 60_000)
  await publish()
  assert.equal((await location()).home_since, utc())
  await share(false)
  advance(60_000)
  const next = await share(true)
  await publish({}, 409)
  assert.equal(await location(), undefined)
  await publish({ sharing_since: next.sharing_since })
  assert.equal((await location()).home_since, utc())
})

test('invite cancellation and expiry, competing acceptance, device session revocation', { timeout: 5000 }, async t => {
  const { address, api, login, connect, advance } = await fixture(t)
  const a = await login('a@example.test')
  const b = await login('b@example.test')
  const c = await login('c@example.test')
  const { token: cancelled } = await api('POST', '/pair/invites', undefined, a)
  await api('DELETE', '/pair/invites', undefined, a)
  await api('POST', '/pair/invites/accept', { token: cancelled }, b, 404)
  const { token: expired } = await api('POST', '/pair/invites', undefined, a)
  advance(86_400_001)
  await api('POST', '/pair/invites/accept', { token: expired }, b, 404)

  const { token } = await api('POST', '/pair/invites', undefined, a)
  const results = await Promise.all([b, c].map(account =>
    fetch(new URL('/v1/pair/invites/accept', 'http://' + address), {
      method: 'POST',
      headers: { Authorization: 'Bearer ' + account.access_token, 'Content-Type': 'application/json' },
      body: JSON.stringify({ token })
    })
  ))
  assert.deepEqual(results.map(result => result.status).sort(), [200, 404])

  const socket = connect(a)
  await socket.next()
  await api('DELETE', '/me/sessions', { device_id: a.device_id }, a)
  assert.equal((await socket.closed)[0], 4001)
  await api('GET', '/me', undefined, a, 401)
})

test('invitation-scoped demo can drive only its own test participant', async t => {
  t.mock.timers.enable({ apis: ['setInterval'] })
  const { api, login, advance } = await fixture(t)
  const phone = await login('phone@example.test')
  const demo = { access_token: 'd'.repeat(43) }
  const other = { access_token: 'e'.repeat(43) }
  const token = (await api('POST', '/pair/invites', {}, phone)).token
  await api('POST', '/demo/pair', { token: 'x'.repeat(43) }, demo, 404)
  const first = await api('POST', '/demo/pair', { token }, demo)
  assert.deepEqual(await api('POST', '/demo/pair', { token }, demo), first)
  await api('POST', '/demo/pair', { token }, other, 404)
  await api('GET', '/me', undefined, demo, 401)
  await api('GET', '/pair/location', undefined, demo, 401)
  await api('PATCH', '/demo/profile', { name: 'Аня' }, other, 401)
  await api('PATCH', '/demo/profile', { name: 'Аня' }, demo)
  assert.equal((await api('GET', '/pair/state', undefined, phone)).pair.partner.name, 'Демо · Аня')
  await api('PUT', '/demo/location', { lat: 45, lon: 39 }, demo)
  assert.equal((await api('GET', '/pair/location', undefined, phone)).location.lat, 45)
  await api('DELETE', '/demo/location', undefined, demo)
  assert.equal((await api('GET', '/pair/location', undefined, phone)).status, 'not_sharing')
  await api('DELETE', '/pair/membership', undefined, phone)
  await api('GET', '/demo/state', undefined, demo, 401)
  const again = (await api('POST', '/pair/invites', {}, phone)).token
  await api('POST', '/demo/pair', { token: again }, demo)
  await api('DELETE', '/demo/pair', undefined, demo)
  assert.equal((await api('GET', '/pair/state', undefined, phone)).pair, null)
  const last = (await api('POST', '/pair/invites', {}, phone)).token
  await api('POST', '/demo/pair', { token: last }, demo)
  advance(24 * 60 * 60_000)
  await api('PATCH', '/demo/profile', { name: 'Поздно' }, demo, 401)
  t.mock.timers.tick(30_000)
  assert.equal((await api('GET', '/pair/state', undefined, phone)).pair, null)
})

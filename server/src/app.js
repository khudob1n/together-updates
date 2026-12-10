import { createServer } from 'node:http'
import { WebSocket, WebSocketServer } from 'ws'
import { openDatabase } from './db.js'

import { ApiError, createApi, object, requireThat } from './api.js'

async function body(request) {
  let length = 0
  const chunks = []
  for await (const chunk of request.iterator({ destroyOnReturn: false })) {
    length += chunk.length
    requireThat(length <= 8192, 413, 'body_too_large')
    chunks.push(chunk)
  }
  try {
    return object(JSON.parse(Buffer.concat(chunks).toString()))
  } catch {
    throw new ApiError(400, 'invalid_body')
  }
}

export function createApp({
  databasePath, otpSecret, sendCode, inviteUrl = 'together://invite',
  locationTtl = 15 * minute, sweepInterval = 1000, now = Date.now
}) {
  const db = openDatabase(databasePath)
  const run = (sql, ...args) => db.prepare(sql).run(...args)
  const get = (sql, ...args) => db.prepare(sql).get(...args)
  const all = (sql, ...args) => db.prepare(sql).all(...args)
  const sockets = new WebSocketServer({ noServer: true, maxPayload: 8192, perMessageDeflate: false })
  const rateLimits = new Map()

  function transaction(operation) {
    db.exec('BEGIN IMMEDIATE')
    try {
      const result = operation()
      db.exec('COMMIT')
      return result
    } catch (error) {
      db.exec('ROLLBACK')
      throw error
    }
  }

  function limit(key, maximum, window) {
    const time = now()
    let record = rateLimits.get(key)
    if (!record || record.until <= time) {
      record = { count: 0, until: time + window }
      rateLimits.set(key, record)
    }
    requireThat(++record.count <= maximum, 429, 'rate_limited')
  }

  const api = createApi({
    db: { run, get, all, transaction }, clients: () => sockets.clients, limit,
    otpSecret, sendCode, inviteUrl, locationTtl, now
  })
  const identity = request => ({ authorization: request.headers.authorization, address: request.socket.remoteAddress })

  const server = createServer(async (request, response) => {
    response.setHeader('Cache-Control', 'no-store')
    response.setHeader('Content-Type', 'application/json; charset=utf-8')
    let result
    try {
      const path = new URL(request.url, 'http://localhost').pathname
      const handler = api.routes.get(request.method + ' ' + path)
      requireThat(handler, 404, 'not_found')
      result = await handler(identity(request), () => body(request))
    } catch (error) {
      response.statusCode = error instanceof ApiError ? error.status : 500
      result = { error: error instanceof ApiError ? error.message : 'internal_error' }
      if (!(error instanceof ApiError)) console.error('HTTP request failed', error.code ?? error.name)
    }
    response.end(JSON.stringify(result))
  })

  server.on('upgrade', (request, transport, head) => {
    try {
      requireThat(request.url === '/v1/ws', 404, 'not_found')
      const session = api.authenticate(identity(request))
      const pair = api.requirePair(session.user_id)
      sockets.handleUpgrade(request, transport, head, socket => {
        socket.userId = session.user_id
        socket.pairId = pair.pair_id
        socket.tokenHash = session.token_hash
        socket.deviceId = session.device_id
        socket.alive = true
        socket.on('error', () => socket.terminate())
        socket.on('pong', () => { socket.alive = true })
        socket.on('message', raw => api.receive(socket, raw))
        api.send(socket, { type: 'ready', pair_id: pair.pair_id })
      })
    } catch (error) {
      const status = error instanceof ApiError ? error.status : 500
      transport.end('HTTP/1.1 ' + status + ' Upgrade Rejected\r\nConnection: close\r\nContent-Length: 0\r\n\r\n')
    }
  })

  const sweep = setInterval(api.expireLocations, sweepInterval).unref()
  const heartbeat = setInterval(() => {
    const time = now()
    for (const [key, record] of rateLimits) {
      if (record.until <= time) rateLimits.delete(key)
    }
    api.expireSessions()
    for (const socket of sockets.clients) {
      if (!socket.alive) socket.terminate()
      else {
        socket.alive = false
        socket.ping()
      }
    }
  }, 30_000).unref()

  return {
    server,
    async close() {
      clearInterval(sweep)
      clearInterval(heartbeat)
      for (const socket of sockets.clients) socket.terminate()
      await new Promise(resolve => sockets.close(resolve))
      await new Promise(resolve => server.close(resolve))
      db.close()
    }
  }
}

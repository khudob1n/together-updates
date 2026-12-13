import { randomUUID } from 'node:crypto'
import { ApiError, requireThat } from './api.js'

export function createUCaller({ UCALLER_KEY: key, UCALLER_SERVICE_ID: id }) {
  if (!key || !/^[1-9]\d*$/.test(id ?? '')) return null
  return async phone => {
    const unique = randomUUID()
    let data
    try {
      const response = await fetch('https://api.ucaller.ru/v1.0/initCall', {
        method: 'POST',
        redirect: 'error',
        signal: AbortSignal.timeout(10_000),
        headers: { Authorization: 'Bearer ' + key + '.' + id, 'Content-Type': 'application/json' },
        body: JSON.stringify({ phone: Number(phone), unique })
      })
      if (response.ok) data = await response.json()
    } catch {
      // The response can contain the code and the caller's number. Never log it.
      throw new ApiError(503, 'call_unavailable')
    }
    requireThat(data?.status === true && Number.isSafeInteger(data.ucaller_id) && data.ucaller_id > 0 &&
      (!data.unique_request_id || data.unique_request_id === unique) &&
      typeof data.code === 'string' && /^\d{4}$/.test(data.code), 503, 'call_unavailable')
    return data.code
  }
}

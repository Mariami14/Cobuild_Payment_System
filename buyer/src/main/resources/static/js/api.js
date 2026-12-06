export class RequestError extends Error {
  constructor(code, status) {
    super(code)
    this.code = code
    this.status = status
  }
}
async function request(path, method = 'GET', body) {
  let response
  try {
    response = await fetch('/api' + path, {
      method, headers: { 'Content-Type': 'application/json', Accept: 'application/json' },
      body: method === 'GET' ? undefined : JSON.stringify(body ?? {})
    })
  } catch {
    throw new RequestError('NETWORK', 0)
  }
  if (!response.ok) {
    const data = await response.json().catch(() => ({}))
    throw new RequestError(data.message || 'genericError', response.status)
  }
  return response.json()
}
const key = encodeURIComponent
const task = (id, suffix = '') => '/tasks/' + key(id) + suffix
export const api = {
  me: () => request('/me'),
  partners: () => request('/partners'),
  tasks: () => request('/tasks'),
  create: () => request('/tasks', 'POST'),
  task: id => request(task(id)),
  draft: (id, data) => request(task(id, '/draft'), 'PUT', data),
  startSearch: (id, data) => request(task(id, '/search'), 'POST', data),
  search: id => request(task(id, '/search')),
  selection: (id, choices, allowPartial = false) => request(task(id, '/selection'), 'PUT', { choices, allowPartial }),
  review: id => request(task(id, '/review'), 'POST'),
  confirm: (id, data) => request(task(id, '/confirm'), 'POST', data),
  stop: id => request(task(id, '/stop'), 'POST'),
  chat: (id, message) => request(task(id, '/chat'), 'POST', { message }),
  demands: filters => request('/demands?' + new URLSearchParams(filters)),
  transferDemands: filters => request('/demands/transfer?' + new URLSearchParams(filters)),
  uploadDemand: data => request('/demands', 'POST', data),
  orders: () => request('/orders'),
  order: id => request('/orders/' + key(id)),
  refund: id => request('/orders/' + key(id) + '/refund', 'POST'),
  balance: () => request('/balance'),
  topup: amount => request('/balance/topups', 'POST', { amount }),
  settle: id => request('/balance/topups/' + key(id) + '/confirm', 'POST'),
  demoBalance: amount => request('/demo/balance', 'POST', { amount }),
  chaos: (merchantId, mode) => request('/demo/chaos', 'POST', { merchantId, mode }),
  merchantMode: (id, mode) => request('/demo/merchant/' + key(id), 'POST', { mode }),
  reset: () => request('/demo/reset', 'POST')
}
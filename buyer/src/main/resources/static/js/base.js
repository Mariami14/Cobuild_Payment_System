import { api } from './api.js'

export const app = document.querySelector('#app')
export const t = key => window.labels[key] ?? ''
export const e = value => String(value ?? '').replace(/[&<>"']/g, c => ({'&':'&amp;', '<':'&lt;', '>':'&gt;', '"':'&quot;', "'":'&#39;'})[c])
export const et = key => e(t(key))
export const cash = value => (Number(value ?? 0) / 100).toLocaleString('en-GB', { minimumFractionDigits: 2, maximumFractionDigits: 2 }) + ' ₾'
export const date = value => value ? new Date(value).toLocaleString('ka-GE', { dateStyle: 'short', timeStyle: 'short' }) : '—'
export const minor = value => {
  const text = String(value).trim().replace(',', '.')
  if (!/^\d{1,7}(?:\.\d{1,2})?$/.test(text)) return NaN
  const [gel, tetri = ''] = text.split('.')
  return Number(gel) * 100 + Number(tetri.padEnd(2, '0'))
}
export const merchant = id => et('merchant') + ' ' + e(id)
export const badge = code => '<span class="status" data-state="' + e(code) + '">' + et(code) + '</span>'
export const heading = (title, action = '') => '<div class="heading"><h1>' + et(title) + '</h1>' + action + '</div>'
export const btn = (text, attrs = '', kind = 'primary') => '<button type="button" class="btn ' + kind + '" ' + attrs + '>' + et(text) + '</button>'
export const link = (href, text, kind = 'secondary') => '<a class="btn ' + kind + '" href="' + e(href) + '">' + et(text) + '</a>'
export const field = (key, input, hint = '') => '<label class="field"><span>' + et(key) + (hint ? ' <small>' + et(hint) + '</small>' : '') + '</span>' + input + '</label>'
export const noData = (key, extra = '') => '<div class="empty panel"><p>' + et(key) + '</p>' + extra + '</div>'
export const put = html => { app.innerHTML = html; app.setAttribute('aria-busy', 'false') }

export function announce(key, error = false) {
  const elem = document.querySelector('#notice')
  elem.textContent = key ? (t(key) || t('genericError')) : ''
  elem.classList.toggle('warning', error)
  elem.hidden = !key
}
export function errorMessage(error) { announce(error.code || 'genericError', true) }
export async function onWork(button, action) {
  if (button?.disabled) return
  if (button) button.disabled = true
  try { await action() }
  catch (error) { errorMessage(error) }
  finally { if (button) button.disabled = false }
}
export async function balanceNav() {
  try { document.querySelector('#nav-balance').textContent = cash((await api.me()).available) }
  catch { document.querySelector('#nav-balance').textContent = '—' }
}
export function bindNewTasks() {
  for (const button of document.querySelectorAll('[data-new-task]')) {
    button.onclick = () => onWork(button, async () => location.assign('/chat/' + (await api.create()).id))
  }
}
export function orderCard(order, compact = false) {
  const items = (order.lines ?? []).map(line => '<li><strong>' + e(line.code) + '</strong><span>× ' + e(line.quantity) + '</span><span>' + cash(line.unitPrice * line.quantity) + '</span></li>').join('')
  const events = (order.events ?? []).map(event => '<li><i></i><span>' + et(event.type) + '</span><time>' + e(date(event.at)) + '</time></li>').join('')
  return '<article class="panel order"><div class="section-head"><div><h3>' + merchant(order.merchantId) + '</h3><p class="muted">' + et('orderId') +
    ' <code>' + e(order.id) + '</code></p></div>' + badge(order.paymentStatus) + '</div>' +
    '<div class="order-details"><ul class="line-list">' + items + '</ul><dl><div><dt>' + et('date') + '</dt><dd>' + e(date(order.events?.[0]?.at)) +
    '</dd></div><div><dt>' + et('shipping') + '</dt><dd>' + cash(order.shipping) + '</dd></div><div><dt>' + et('total') + '</dt><dd><strong>' + cash(order.total) +
    '</strong></dd></div>' + (order.paymentStatus === 'PAID' ? '<div><dt>' + et('delivery') + '</dt><dd>' + et(order.deliveryStatus) + '</dd></div>' : '') +
    '</dl></div>' + (compact ? '' : '<details><summary>' + et('timeline') + '</summary><ol class="timeline">' + events + '</ol><p class="muted">' +
    et('lastChecked') + ' · ' + e(date(order.lastCheckedAt)) + '</p></details>') +
    (!compact && ['PAID', 'REFUND_PENDING'].includes(order.paymentStatus) ?
      btn('refund', 'data-refund="' + e(order.id) + '"', 'secondary') : '') + '</article>'
}

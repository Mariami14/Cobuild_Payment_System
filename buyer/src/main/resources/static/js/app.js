import { api } from './api.js'
import { app, t, e, et, cash, date, minor, merchant, badge, heading, btn, link, field, noData, put,
  announce, errorMessage, onWork, balanceNav, bindNewTasks, orderCard } from './base.js'
import { openChat } from './chat.js'

const createButton = () => btn('newTask', 'data-new-task')
const newIcon = '<span aria-hidden="true">↗</span>'

async function home() {
  const illustration = '<div class="hero-illustration" aria-hidden="true"><div class="orbit orbit-a"></div><div class="orbit orbit-b"></div>' +
    '<div class="floating window"><span class="window-top"><i></i><i></i><i></i></span><div class="window-line"><b>BP-01</b><span>32.00 ₾</span></div>' +
    '<div class="window-line"><b>OF-01</b><span>17.00 ₾</span></div><div class="window-line"><b>SP-01</b><span>6.00 ₾</span></div></div>' +
    '<div class="floating tick">✓</div></div>'
  put('<section class="hero"><div><h1>' + et('heading') + '</h1><p>' + et('heroText') + '</p><div class="actions">' +
    createButton() + link('/orders', 'orders') + '</div></div>' + illustration + '</section>' +
    '<section class="home-section"><div class="section-head"><h2>' + et('partners') + '</h2></div><div class="tiles" id="partners"><p class="muted">' + et('loading') +
    '</p></div></section><section class="home-section"><h2>' + et('steps') + '</h2><div class="tiles">' +
    [1, 2, 3].map((index) => '<div class="step"><span class="step-icon" aria-hidden="true">' + ['⌕', '▤', '✓'][index-1] +
      '</span><h3>' + et('step'+index) + '</h3><p>' + et('step'+index+'detail') + '</p></div>').join('') + '</div></section>')
  bindNewTasks()
  try {
    const partners = await api.partners()
    document.getElementById('partners').innerHTML = partners.map(partner =>
      '<article class="panel partner"><span class="vendor-mark vendor-' + e(partner.id) + '">' + e(partner.id) +
      '</span><div><h3>' + merchant(partner.id) + '</h3><span class="availability ' + (partner.available ? 'up' : '') + '">' +
      et(partner.available ? 'online' : 'offline') + '</span></div><span class="integration">' + e(partner.integration) + '</span></article>').join('')
  } catch (error) { document.getElementById('partners').innerHTML = noData('NETWORK'); errorMessage(error) }
}

async function tasks() {
  const all = await api.tasks()
  put(heading('tasks', createButton()) + (all.length ? '<div class="stack">' + all.map(task => {
    const lines = task.draft?.lines ?? []
    const progress = task.orders?.filter(order => order.paymentStatus === 'PAID').length ?? Object.values(task.search?.merchants ?? {}).filter(m => m.status !== 'LOADING').length
    const denominator = task.orders?.length ?? (task.search ? 3 : 0)
    const title = task.draft?.description || lines.map(line => line.code).filter(Boolean).join(', ') || t('taskTitle')
    const detail = [lines.length + ' ' + t('codes'), t('progress')+' '+progress+'/'+denominator,
      task.draft?.deadlineDays ? task.draft.deadlineDays + ' ' + t('days') : '', t('planned')+' '+cash(task.review?.total), t('spent')+' '+cash(task.spent)].filter(Boolean).join(' · ')
    return '<article class="panel task-card"><div><h3>' + e(title) + '</h3><p class="muted">' + e(detail) + '</p></div>' + badge(task.status) +
      '<div class="actions">' + link('/chat/' + task.id, 'open') +
      (['ACTIVE','AWAITING_CONSENT','PROCESSING'].includes(task.status) ? btn('stop','data-task-stop="' + e(task.id) + '"','text') : '') + '</div></article>'
  }).join('') + '</div>' : noData('noTasks', createButton())))
  bindNewTasks()
  for (const button of app.querySelectorAll('[data-task-stop]')) button.onclick = () => {
    if (window.confirm(t('stopConfirm'))) onWork(button, async () => { await api.stop(button.dataset.taskStop); await tasks() })
  }
}

async function orders() {
  const all = await api.orders()
  put(heading('orders') + (all.length ? '<div class="stack" id="orders-list">' + all.map(order => orderCard(order)).join('') + '</div>' : noData('noOrders', createButton())))
  bindNewTasks()
  for (const button of app.querySelectorAll('[data-refund]')) button.onclick = () => {
    if (window.confirm(t('refundConfirm'))) onWork(button, async () => { await api.refund(button.dataset.refund); await balanceNav(); await orders() })
  }
  if (all.some(order => ['CREATED', 'PAYMENT_PENDING'].includes(order.paymentStatus))) {
    clearTimeout(orderTimer)
    orderTimer = setTimeout(() => { if (!app.querySelector('details[open]') && !document.hidden) orders().catch(errorMessage) }, 2200)
  }
}
let orderTimer
document.addEventListener('visibilitychange', () => {
  if (!document.hidden && document.body.dataset.screen === 'orders') orders().catch(errorMessage)
})
async function balance() {
  const account = await api.balance()
  const rows = account.movements.map(movement => '<tr><td>' + e(date(movement.at)) + '</td><td>' +
    et(movement.type) + '</td><td>' + cash(movement.amount) + '</td><td>' + badge(movement.status) + '</td><td>' +
    (movement.type === 'TOPUP' && movement.status === 'PENDING' ? btn('approveTopup', 'data-topup="' + e(movement.id) + '"', 'secondary') : '') + '</td></tr>').join('')
  const presets = ['NONE','FAIL_NEXT','TIMEOUT_AFTER_COMMIT','DUPLICATE_CALLBACK','REFUND_PENDING','SLOW','HOSTILE','OVERCHARGE']
  put(heading('balance', btn('topup','id="toggle-topup" aria-controls="topup-form" aria-expanded="false"')) +
    '<div class="metrics">' + [['available','available'],['reserved','reserved'],['spent','spent'],['pendingTopup','pending']].map(([label, key]) =>
    '<div class="metric panel"><span>' + et(label) + '</span><strong>' + cash(account[key]) + '</strong></div>').join('') +
    '</div><form id="topup-form" class="panel topup" hidden><p>' + et('topupSim') + '</p>' +
    field('amount','<input inputmode="decimal" name="amount" placeholder="50.00" required>') + '<button class="btn primary">' +
    et('topup') + '</button></form><section class="panel content-panel"><h2>' + et('movements') + '</h2>' + (rows ?
    '<div class="table-wrap"><table><thead><tr><th>' + et('date') + '</th><th>' + et('type') + '</th><th>' + et('amount') +
    '</th><th>' + et('status') + '</th><th></th></tr></thead><tbody>' + rows + '</tbody></table></div>' : '<p class="muted">' + et('noMoves') + '</p>') +
    '</section><details class="panel demo-controls" id="demo-controls"><summary>' + et('demoSettings') + '</summary><p class="muted">' +
    et('simTitle') + '</p><div class="actions">' + btn('lowBalance','id="set-low"','secondary') + btn('restoreBalance','id="set-normal"','secondary') +
    btn('reset','id="reset"','secondary') + '</div><form id="chaos-form" class="actions"><label class="field"><span>' + et('merchant') +
    '</span><select name="merchant"><option>A</option><option>B</option><option>C</option></select></label><label class="field"><span>' +
    et('demoScenario') + '</span><select name="mode">' + presets.map(p => '<option value="' + p + '">' + et(p) + '</option>').join('') +
    '</select></label><button class="btn secondary">' + et('apply') + '</button></form></details>')
  const toggle = app.querySelector('#toggle-topup'), topup = app.querySelector('#topup-form')
  toggle.onclick = () => {
    topup.hidden = !topup.hidden
    toggle.setAttribute('aria-expanded', String(!topup.hidden))
    if (!topup.hidden) topup.elements.amount.focus()
  }
  topup.onsubmit = event => {
    event.preventDefault()
    const amount = minor(topup.elements.amount.value)
    if (!amount) return announce('INVALID_AMOUNT', true)
    onWork(event.submitter, async () => { await api.topup(amount); await balance(); announce('pendingTopup') })
  }
  for (const button of app.querySelectorAll('[data-topup]')) button.onclick = () => onWork(button, async () => {
    await api.settle(button.dataset.topup); await balance(); await balanceNav(); announce('saved')
  })
  for (const [id, amount] of [['set-low',1000],['set-normal',50000]]) {
    const button = document.getElementById(id)
    button.onclick = () => onWork(button, async () => { await api.demoBalance(amount); await balance(); await balanceNav(); announce('saved') })
  }
  document.getElementById('reset').onclick = event => {
    if (window.confirm(t('resetConfirm'))) onWork(event.target, async () => { await api.reset(); sessionStorage.clear(); await balance(); await balanceNav(); announce('saved') })
  }
  document.getElementById('chaos-form').onsubmit = event => {
    event.preventDefault()
    const form = event.currentTarget, id = form.elements.merchant.value, mode = form.elements.mode.value
    onWork(event.submitter, async () => {
      if (['NONE','SLOW','HOSTILE','OVERCHARGE'].includes(mode)) await api.merchantMode(id, mode)
      if (!['SLOW','HOSTILE','OVERCHARGE'].includes(mode)) await api.chaos(id, mode)
      announce('saved')
    })
  }
  if (location.hash === '#demo-controls') document.getElementById('demo-controls').open = true
}
function profile() {
  put(heading('profile')+'<article class="panel content-panel"><h2>'+et('profileTitle')+'</h2><p class="muted">'+et('profileHint')+
    '</p><div class="actions">'+link('/balance','balance')+link('/tasks','tasks')+link('/orders','orders')+'</div></article>')
}

balanceNav()
const routes = { home, balance, tasks, orders, profile, chat: () => openChat(document.body.dataset.task) }
Promise.resolve().then(routes[document.body.dataset.screen]).catch(error => { put(noData(error.code || 'genericError', link('/', 'home'))); errorMessage(error) })

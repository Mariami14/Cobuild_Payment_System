import { api } from './api.js'
import { app, t, e, et, cash, date, minor, merchant, badge, heading, btn, link, field, put,
  announce, errorMessage, onWork, balanceNav, orderCard } from './base.js'

const emptyLine = () => ({ code: '', quantity: 1, name: '' })
const demo = { description: '', vin: '', budget: 8500, deadlineDays: 3, lines: [
    {code:'0446542160',quantity:1}, {code:'04152YZZA1',quantity:1}, {code:'9091901253',quantity:4}
  ] }
const check = (name, key, checked) => '<label class="check"><input type="checkbox" name="' + name + '"' + (checked ? ' checked' : '') +
    '><span>' + et(key) + '</span></label>'
const partValue = value => value == null ? '' : e(value)

export async function openChat(id) {
  let task = await api.task(id)
  let results = task.search
  let choices = task.selection ?? {}
  let totals = task.review
  let review = task.review
  let dirty = Boolean(task.draftDirty)
  let selectionBusy = false
  let draftTimer
  let pollTimer
  let searchBusy = false
  let draft = task.draft ?? {}
  let manuallyChosen = Boolean(Object.keys(choices).length && task.review)
  const expanded = new Set()
  const storage = 'natsilo.draft.' + id
  try {
    const stored = JSON.parse(sessionStorage.getItem(storage))
    if (stored && !task.confirmed && !task.stopped) {
      const comparable = value => JSON.stringify(value, Object.keys(value).sort())
      dirty = dirty || comparable(stored) !== comparable(draft) || JSON.stringify(stored.lines) !== JSON.stringify(draft.lines)
      draft = stored
    }
  } catch {}
  function editable() { return !task.confirmed && !task.stopped }
  put(heading('taskTitle', '<div class="actions">' + (editable() ? btn('stop','id="task-stop"','text') : '') + link('/tasks','tasks') + '</div>') +
      '<div class="workspace"><div class="chat-main"><details class="panel form-panel" id="task-details" open>' +
      '<summary>' + et('taskForm') + '</summary><form id="task-form" novalidate></form></details>' +
      '<section id="search-area"></section><section id="review-area"></section><section id="tracking" aria-live="polite"></section>' +
      '<section class="panel chat-panel"><h2>' + et('chat') + '</h2><div id="history" class="history" aria-live="polite"></div>' +
      '<form class="compose"><label class="sr-only" for="prompt">' + et('chat') + '</label><textarea id="prompt" name="message" maxlength="1500" rows="2" placeholder="' +
      et('chatPlaceholder') + '" required></textarea><button class="btn primary">' + et('send') + '</button></form></section></div>' +
      '<aside id="basket" class="basket"></aside></div>')
  const form = document.getElementById('task-form')
  const basket = document.getElementById('basket')
  const searchArea = document.getElementById('search-area')
  const reviewArea = document.getElementById('review-area')
  const tracking = document.getElementById('tracking')
  const details = document.getElementById('task-details')
  const stopAction = document.getElementById('task-stop')
  if (stopAction) stopAction.onclick = () => stop(stopAction)

  function formRows(lines) {
    return lines.map((line, index) => '<div class="part-row" data-part-row>' +
        field('part', '<input name="code" placeholder="0446542160" maxlength="40" autocomplete="off" value="' + partValue(line.code) + '" required>') +
        field('quantity', '<input name="quantity" type="number" min="1" max="100" value="' + partValue(line.quantity) + '" required>') +
        field('partName', '<input name="name" maxlength="100" value="' + partValue(line.name) + '">', 'optional') + btn('remove','data-remove="' + index + '"','text') +
        '<p class="field-error" aria-live="polite"></p></div>').join('')
  }
  function renderForm() {
    const lines = draft.lines?.length ? draft.lines : [emptyLine()]
    const budget = draft.budgetText ?? (draft.budget == null ? '' : (draft.budget / 100).toFixed(2))
    form.innerHTML = '<fieldset ' + (editable() ? '' : 'disabled') + '><div class="input-pair">' +
        field('description','<textarea name="description" maxlength="1500" rows="2">' + e(draft.description) + '</textarea>','optional') +
        field('vin','<input name="vin" maxlength="80" autocomplete="off" value="' + e(draft.vin) + '">','optional') +
        '</div><div id="part-rows">' + formRows(lines) + '</div><div class="actions row-tools">' + btn('addPart','data-add','secondary') +
        btn('example','data-example','text') + '</div><div class="constraints"><div>' + check('budgetOn','budgetSwitch',draft.budgetEnabled ?? draft.budget != null) +
        '<div id="budget-value">' + field('budget','<input inputmode="decimal" name="budget" value="' + e(budget) + '">') + '</div>' +
        '<p class="hint" id="budget-hint">' + et('noBudget') + '</p><p id="budget-error" class="field-error"></p></div><div>' +
        field('deadline','<input name="deadline" type="number" min="1" max="365" value="' + partValue(draft.deadlineDays) + '">','optional') +
        '<p class="hint" id="deadline-hint">' + et('noDeadline') + '</p><p id="deadline-error" class="field-error"></p></div></div><div class="options">' +
        check('allowPartial','allowPartial',draft.allowPartial) + '<div id="continue-options">' +
        check('continueSearch','continueSearch',draft.continueSearch) + '<p class="hint" id="continue-hint">' + et('manualSearch') +
        '</p></div></div><button type="submit" id="search-button" class="btn primary">' + et('find') + '</button></fieldset>'
    showOptional()
  }
  function showOptional() {
    const controls = form.elements
    form.querySelector('#budget-value').hidden = !controls.budgetOn.checked
    form.querySelector('#budget-hint').hidden = controls.budgetOn.checked
    form.querySelector('#deadline-hint').hidden = Boolean(controls.deadline.value)
    form.querySelector('#continue-options').hidden = !controls.deadline.value
    form.querySelector('#continue-hint').hidden = !controls.continueSearch.checked
  }
  function readDraft() {
    const elements = form.elements
    return {
      description: elements.description.value, vin: elements.vin.value,
      budget: elements.budgetOn.checked ? minor(elements.budget.value) : null,
      budgetText: elements.budget.value, budgetEnabled: elements.budgetOn.checked,
      deadlineDays: elements.deadline.value ? Number(elements.deadline.value) : null,
      allowPartial: elements.allowPartial.checked,
      continueSearch: Boolean(elements.deadline.value) && elements.continueSearch.checked,
      lines: [...form.querySelectorAll('[data-part-row]')].map(row => ({
        code: row.querySelector('[name=code]').value.trim().toUpperCase(),
        quantity: Number(row.querySelector('[name=quantity]').value),
        name: row.querySelector('[name=name]').value
      }))
    }
  }
  function saveDraft() {
    try { sessionStorage.setItem(storage, JSON.stringify(draft)) } catch {}
    clearTimeout(draftTimer)
    draftTimer = setTimeout(() => api.draft(id, draft).catch(error => { if (error.code !== 'TASK_LOCKED') errorMessage(error) }), 350)
  }
  function changeDraft() {
    draft = readDraft()
    if (!dirty) {
      dirty = true; totals = null; review = null
      renderBasket(); renderReview()
    }
    showOptional(); saveDraft()
  }
  function validate() {
    for (const item of form.querySelectorAll('.field-error')) item.textContent = ''
    let invalid
    const rows = [...form.querySelectorAll('[data-part-row]')]
    const occurrences = new Map()
    for (const line of draft.lines) occurrences.set(line.code, (occurrences.get(line.code) ?? 0) + 1)
    draft.lines.forEach((line, index) => {
      const issues = []
      const row = rows[index]
      if (!/^[A-Z0-9][A-Z0-9._/-]{0,39}$/.test(line.code)) issues.push(['INVALID_CODE','code'])
      else if (occurrences.get(line.code) > 1) issues.push(['DUPLICATE_CODE','code'])
      if (!Number.isInteger(line.quantity) || line.quantity < 1 || line.quantity > 100) issues.push(['INVALID_QUANTITY','quantity'])
      row.querySelector('.field-error').textContent = issues.map(([key]) => t(key)).join(' ')
      if (issues.length) invalid ??= row.querySelector('[name=' + issues[0][1] + ']')
    })
    if (draft.budgetEnabled && (!(draft.budget > 0) || draft.budget > 100000000)) {
      form.querySelector('#budget-error').textContent = t('INVALID_BUDGET'); invalid ??= form.elements.budget
    }
    if (draft.deadlineDays !== null && (!Number.isInteger(draft.deadlineDays) || draft.deadlineDays < 1 || draft.deadlineDays > 365)) {
      form.querySelector('#deadline-error').textContent = t('INVALID_DEADLINE'); invalid ??= form.elements.deadline
    }
    if (invalid) { invalid.focus(); return false }
    return true
  }
  function start() {
    const trigger = form.querySelector('#search-button')
    draft = readDraft()
    if (!validate()) return
    onWork(trigger, async () => {
      announce('')
      clearTimeout(draftTimer);clearTimeout(pollTimer)
      searchBusy = true
      try {
        results = await api.startSearch(id, draft)
        dirty = false; totals = null; review = null; choices = {}; manuallyChosen = false
        try { sessionStorage.removeItem(storage) } catch {}
        details.open = false
        renderSearch(); renderReview(); renderBasket()
        trackSearch()
        searchArea.scrollIntoView({ block:'nearest' })
      } finally { searchBusy = false }
    })
  }
  form.addEventListener('input', changeDraft)
  form.addEventListener('change', showOptional)
  form.addEventListener('submit', event => { event.preventDefault(); if (!searchBusy) start() })
  form.addEventListener('click', event => {
    const click = event.target.closest('button')
    if (!click || !editable()) return
    if (click.matches('[data-add]')) {
      draft = readDraft(); if (draft.lines.length >= 20) return
      draft.lines.push(emptyLine()); renderForm(); changeDraft()
      form.querySelector('[data-part-row]:last-child [name=code]').focus()
    } else if (click.matches('[data-remove]')) {
      draft = readDraft(); draft.lines.splice(Number(click.dataset.remove), 1)
      renderForm(); changeDraft()
    } else if (click.matches('[data-example]')) {
      draft = structuredClone(demo); renderForm(); changeDraft()
    }
  })
  function progressRow(status, checkedAt, id) {
    return '<span class="check-result" title="' + e(date(checkedAt)) + '">' + merchant(id) + ' ' + badge(status) + '</span>'
  }
  function offerCard(line, offer, lowest) {
    const disabled = !editable() || results.status === 'LOADING' || offer.stock < line.quantity || offer.compatibility === 'NO' || offer.late
    const selected = choices[line.code] === offer.id
    const arrives = new Date(offer.checkedAt); arrives.setDate(arrives.getDate() + offer.deliveryDays)
    return '<article class="offer' + (selected ? ' is-selected' : '') + '"><div class="offer-top"><div><div class="muted">' + e(offer.brand) +
        ' · ' + merchant(offer.merchantId) + '</div><h4>' + e(offer.name) + '</h4><div class="sku"><code>' + e(offer.sku) +
        '</code>' + btn('copy','data-copy="' + e(offer.sku) + '"','text') + '</div></div><div class="price"><strong>' + cash(offer.unitPrice) +
        '</strong><small>' + et('unitPrice') + '</small></div></div><div class="tags">' + badge(offer.matchType) + badge(offer.compatibility) +
        (offer.late ? '<span class="status" data-state="ERROR">' + et('late') + '</span>' : '') +
        (selected && !manuallyChosen ? '<span class="status accent">' + et('recommended') + '</span>' : '') +
        (lowest && !offer.late ? '<span class="status accent">' + et('cheapest') + '</span>' : '') + '</div><dl class="offer-meta">' +
        '<div><dt>' + et('stock') + '</dt><dd>' + e(offer.stock) + '</dd></div><div><dt>' + et('delivery') + '</dt><dd>' +
        e(arrives.toLocaleDateString('ka-GE')) + ' · ' + e(offer.deliveryDays) + ' ' + et('days') + '</dd></div><div><dt>' +
        et('shipping') + '</dt><dd>' + cash(offer.shipping) + '</dd></div></dl><div class="offer-bottom"><div><span class="muted">' +
        et('lineTotal') + '</span><strong>' + cash(offer.lineTotal) + '</strong><small>' + et('lastChecked') + ' · ' + e(date(offer.checkedAt)) +
        '</small></div><label class="radio"><input type="radio" name="pick-' + e(line.code) + '" data-code="' + e(line.code) + '" value="' +
        e(offer.id) + '"' + (selected ? ' checked' : '') + (disabled ? ' disabled' : '') + '>' + et('choose') + '</label></div></article>'
  }
  function renderSearch() {
    if (!results?.merchants || task.confirmed) { searchArea.innerHTML = ''; return }
    const loading = results.status === 'LOADING'
    const platforms = Object.entries(results.merchants)
    const failures = platforms.filter(([, value]) => ['TIMEOUT','ERROR'].includes(value.status)).length
    const header = '<div class="section-head"><h2>' + et(loading ? 'searching' : 'results') + '</h2>' +
        (!loading && (failures > 0 || draft.continueSearch) && editable() ? btn('retry','data-retry','secondary') : '') + '</div><div class="search-checks" aria-live="polite">' +
        platforms.map(([id,value]) => progressRow(value.status,value.checkedAt,id)).join('') + '</div>'
    const entries = results.results ?? (results.lines ?? []).map(line => ({ ...line, offers: [], progress: results.merchants }))
    searchArea.innerHTML = '<div class="results-head">' + header + '</div>' + (!loading && failures === 3 ? '<p class="callout">' + et('allFailed') + '</p>' : '') +
        entries.map(line => {
          const count = expanded.has(line.code) ? 10 : 3
          const cheapest = new Map()
          for (const offer of line.offers) if (offer.stock >= line.quantity && offer.compatibility === 'YES' && !offer.late && !cheapest.has(offer.matchType)) cheapest.set(offer.matchType,offer.id)
          return '<section class="part-section panel" data-part-code="' + e(line.code) + '"><div class="section-head"><h3><code>' + e(line.code) +
              '</code> <span class="muted">× ' + e(line.quantity) + '</span> ' + e(line.name) + '</h3>' +
              (line.offers.length > 3 ? btn(expanded.has(line.code) ? 'less' : 'more','data-more="' + e(line.code) + '"','text') : '') +
              '</div><div class="line-checks">' + Object.entries(line.progress).map(([id,value]) => progressRow(value.status,value.checkedAt,id)).join('') +
              '</div>' + (!line.offers.length ? '<p class="muted empty-line">' + et(loading ? 'searching' : failures === 3 ? 'allFailed' : 'empty') + '</p>' :
                  '<fieldset class="offer-list">' + line.offers.slice(0,count).map(offer => offerCard(line,offer,cheapest.get(offer.matchType) === offer.id)).join('') +
                  '<label class="radio skip-offer"><input type="radio" name="pick-' + e(line.code) + '" data-code="' + e(line.code) + '" value="SKIP"' +
                  (!choices[line.code] || choices[line.code] === 'SKIP' ? ' checked' : '') + (!editable() || loading ? ' disabled' : '') + '>' +
                  et('skip') + '</label></fieldset>') + '</section>'
        }).join('')
  }
  async function trackSearch() {
    try {
      results = await api.search(id)
      choices = results.selection ?? choices
      renderSearch(); renderBasket()
      if (results.status === 'LOADING') pollTimer = setTimeout(trackSearch, 1000)
      else if (!dirty && editable()) {
        if (Object.keys(choices).length) await updateTotals(false)
        else renderBasket()
      }
    } catch (error) { errorMessage(error) }
  }
  searchArea.addEventListener('click', event => {
    const button = event.target.closest('button')
    if (!button) return
    if (button.hasAttribute('data-retry')) start()
    if (button.dataset.more) {
      const code = button.dataset.more
      if (expanded.has(code)) expanded.delete(code); else expanded.add(code)
      renderSearch()
      for (const candidate of searchArea.querySelectorAll('[data-more]')) if (candidate.dataset.more === code) candidate.focus()
    }
    if (button.dataset.copy) onWork(button, async () => { await navigator.clipboard.writeText(button.dataset.copy); announce('copied') })
  })
  searchArea.addEventListener('change', async event => {
    const input = event.target
    if (!input.dataset.code || selectionBusy) return
    const previous = {...choices}
    choices[input.dataset.code] = input.value
    manuallyChosen = true
    renderSearch(); renderReview()
    if (!dirty) {
      try { await updateTotals(true) }
      catch (error) { choices = previous; renderSearch(); errorMessage(error) }
    }
    for (const element of searchArea.querySelectorAll('input[data-code]')) if (element.dataset.code === input.dataset.code && element.value === input.value) element.focus()
  })
  async function updateTotals(changed) {
    selectionBusy = true
    if (changed) review = null
    try {
      if (changed || !review) totals = await api.selection(id, choices)
    } finally {
      selectionBusy = false; renderBasket(); renderReview()
    }
  }
  function issues(value) {
    if (!value) return ''
    return (value.overBudgetBy > 0 ? '<p class="callout bad">' + et('overBudget') + ' · ' + cash(value.overBudgetBy) + '</p>' : '') +
        (value.shortfall > 0 ? '<p class="callout bad">' + et('shortfall') + ' · ' + cash(value.shortfall) + ' <a href="/balance">' + et('topup') + '</a></p>' : '')
  }
  function renderBasket() {
    if (!editable() || !results || dirty || results.status !== 'DONE') { basket.innerHTML = ''; return }
    const picked = Object.entries(choices).filter(([, id]) => id !== 'SKIP')
    if (!picked.length) { basket.innerHTML = ''; return }
    basket.innerHTML = '<section class="panel basket-panel"><div><h2>' + et('summary') + '</h2><div class="basket-codes">' +
        picked.map(([code]) => '<code>' + e(code) + '</code>').join('') + '</div></div><div><p class="muted">' + et('total') +
        '</p><strong class="basket-total">' + (totals ? cash(totals.total) : '—') + '</strong>' + issues(totals) +
        (totals && draft.budget != null && !(totals.overBudgetBy > 0) ? '<p class="hint">' + et('budgetLeft') + ' · ' + cash(draft.budget - totals.total) + '</p>' : '') +
        btn('review','data-review' + (selectionBusy ? ' disabled' : '')) + '</div></section>'
  }
  basket.addEventListener('click', event => {
    const button = event.target.closest('[data-review]')
    if (!button || selectionBusy) return
    onWork(button, async () => {
      announce('')
      review = await api.review(id); totals = review
      renderReview();renderBasket()
      reviewArea.querySelector('h2')?.focus()
    })
  })
  function renderReview() {
    if (!review || !editable() || dirty) { reviewArea.innerHTML = ''; return }
    const groups = review.groups ?? []
    const missing = review.missingCodes ?? []
    const unknown = groups.some(group => group.lines.some(line => line.compatibility === 'UNKNOWN'))
    const blocked = !groups.length || review.shortfall > 0 || review.overBudgetBy > 0 || (missing.length && !review.allowPartial)
    reviewArea.innerHTML = '<section class="panel review-panel"><h2 tabindex="-1">' + et('reviewTitle') + '</h2>' +
        groups.map(group => '<div class="review-group"><div class="section-head"><h3>' + merchant(group.merchantId) +
            '</h3><strong>' + cash(group.total) + '</strong></div><ul class="line-list">' + group.lines.map(line => '<li><span><code>' +
                e(line.code) + '</code> · ' + e(line.brand) + '</span><span>× ' + e(line.quantity) + ' · ' + e(line.deliveryDays) + ' ' +
                et('days') + '</span><span>' + et(line.compatibility) + '</span><strong>' + cash(line.unitPrice * line.quantity) +
                '</strong></li>').join('') + '</ul><p class="muted">' + et('shipping') + ' · ' + cash(group.shipping) + '</p></div>').join('') +
        (missing.length ? '<p class="callout">' + et('missing') + ' · ' + e(missing.join(', ')) + '</p>' +
            (review.allowPartial ? check('partial','partialConsent',false) : '<p class="hint">' + et('partialRequired') + '</p>') : '') +
        (unknown ? check('unknown','unknownConsent',false) : '') + '<dl class="review-totals"><div><dt>' + et('total') + '</dt><dd><strong>' +
        cash(review.total) + '</strong></dd></div>' + (review.budget != null ? '<div><dt>' + et('budget') + '</dt><dd>' + cash(review.budget) + '</dd></div>' : '') +
        '<div><dt>' + et('available') + '</dt><dd>' + cash(review.available) + '</dd></div><div><dt>' + et('remaining') + '</dt><dd>' +
        cash(review.available - review.total) + '</dd></div></dl>' + issues(review) + '<div class="actions">' +
        btn('confirm','data-confirm' + (blocked || missing.length || unknown ? ' disabled' : '')) +
        btn('editSelection','data-edit','secondary') + btn('stop','data-stop','text') + '</div></section>'
    const confirm = reviewArea.querySelector('[data-confirm]')
    for (const input of reviewArea.querySelectorAll('input[type=checkbox]')) input.onchange = () => {
      confirm.disabled = blocked || [...reviewArea.querySelectorAll('input[type=checkbox]')].some(control => !control.checked)
    }
  }
  function confirmKey(reviewId) { return 'natsilo.confirm.' + reviewId }
  async function confirmPurchase(button) {
    const current = review
    const storageKey = confirmKey(current.reviewId)
    let idempotencyKey = sessionStorage.getItem(storageKey)
    if (!idempotencyKey) { idempotencyKey = crypto.randomUUID(); sessionStorage.setItem(storageKey,idempotencyKey) }
    try {
      task = await api.confirm(id, { reviewId: current.reviewId, idempotencyKey, partialConsent: Boolean(reviewArea.querySelector('[name=partial]:checked')), unknownConsent: Boolean(reviewArea.querySelector('[name=unknown]:checked')) })
      sessionStorage.removeItem(storage)
      if (stopAction) stopAction.hidden = true
      review = null; renderForm(); renderSearch(); renderReview(); renderBasket(); renderTracking()
      details.open = false; tracking.scrollIntoView({block:'nearest'}); watchOrders()
    } catch (error) {
      if (['PRICE_CHANGED','OUT_OF_STOCK','DEADLINE_UNAVAILABLE'].includes(error.code)) {
        review = null; totals = null; renderReview(); renderBasket(); trackSearch()
      }
      if (error.code === 'INSUFFICIENT_FUNDS') { review = await api.review(id); totals = review; renderReview(); renderBasket() }
      throw error
    }
  }
  function stop(button) {
    if (!window.confirm(t('stopConfirm'))) return
    onWork(button, async () => {
      task = await api.stop(id); if (stopAction) stopAction.hidden = true; renderForm(); renderSearch(); renderReview(); renderBasket(); renderTracking(); watchOrders()
    })
  }
  reviewArea.addEventListener('click', event => {
    const button = event.target.closest('button')
    if (!button) return
    if (button.matches('[data-edit]')) { review = null; renderReview(); searchArea.scrollIntoView({block:'nearest'}) }
    if (button.matches('[data-confirm]')) onWork(button, () => confirmPurchase(button))
    if (button.matches('[data-stop]')) stop(button)
  })
  tracking.addEventListener('click', event => { const button = event.target.closest('[data-stop]'); if (button) stop(button) })
  function renderTracking() {
    if (!task.confirmed && !task.stopped) { tracking.innerHTML = ''; return }
    tracking.innerHTML = '<div class="section-head tracking-head"><h2>' + et('orders') + ' ' + badge(task.status) + '</h2>' +
        (task.status === 'PROCESSING' ? btn('stop','data-stop','secondary') : link('/orders','orders')) + '</div><div class="stack">' +
        (task.orders ?? []).map(order => orderCard(order,true)).join('') + '</div>'
  }
  let orderTimer
  async function watchOrders() {
    clearTimeout(orderTimer)
    if (!(task.orders ?? []).some(order => ['CREATED','PAYMENT_PENDING'].includes(order.paymentStatus))) { balanceNav(); return }
    orderTimer = setTimeout(async () => {
      try { task = await api.task(id); renderTracking(); watchOrders() }
      catch (error) { errorMessage(error) }
    }, 1000)
  }
  const compose = app.querySelector('.compose')
  const history = document.getElementById('history')
  function renderHistory(waiting = false) {
    history.innerHTML = (task.history ?? []).map(message => '<div class="bubble ' + (message.role === 'user' ? 'from-user' : 'from-agent') +
        '">' + e(message.text) + '</div>').join('') + (waiting ? '<p class="hint">' + et('chatWaiting') + '</p>' : '')
  }
  compose.onsubmit = event => {
    event.preventDefault()
    const content = compose.elements.message.value.trim()
    if (!content) return
    onWork(event.submitter, async () => {
      task.history ??= []; task.history.push({role:'user',text:content}); renderHistory(true)
      try {
        const reply = await api.chat(id,content)
        task.history.push({role:'assistant',text:reply.text}); compose.elements.message.value = ''
      } finally { renderHistory() }
    })
  }
  renderForm(); renderSearch(); renderReview(); renderTracking(); renderBasket(); renderHistory()
  if (!editable()) details.open = false
  if (!dirty && editable() && results?.status) trackSearch()
  if (task.confirmed || task.stopped) watchOrders()
}
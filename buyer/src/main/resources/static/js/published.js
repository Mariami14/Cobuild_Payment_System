import { api } from './api.js';
import { readDemand } from './demand-file.js';

const pages = {
    home: { label: 'მთავარი', icon: '⌂', path: '/' },
    agent: { label: 'ნაწილო · ჩატი', icon: '✦', path: '/chat' },
    orders: { label: 'ჩემი შეკვეთები', icon: '▣', path: '/orders' },
    profile: { label: 'პროფილი და ბალანსი', icon: '◉', path: '/profile' },
    demands: { label: 'მოთხოვნები', icon: '≡', path: '/demands' }
};
const merchants = {
    A: { name: 'ვიზარი', color: '#23699d', href: 'https://www.vozar.ge/ka/offers?partNumber=1780138011' },
    B: { name: 'მოტორ ჰაბი', color: '#954c87' },
    C: { name: 'ავტო კოდი', color: '#c57e38' }
};
const labels = {
    ACTIVE: 'დავალება ღიაა', AWAITING_CONSENT: 'ელოდება შენს დასტურს',
    PROCESSING: 'ელოდება დადასტურებას', COMPLETED: 'შესრულებულია',
    PARTIAL: 'ნაწილობრივ დასრულებულია', FAILED: 'უარყოფილია', STOPPED: 'შეჩერებულია',
    CREATED: 'შეკვეთა შეიქმნა', PAYMENT_PENDING: 'გადახდა მოწმდება',
    PAID: 'გადახდილია', REFUND_PENDING: 'დაბრუნება მიმდინარეობს', REFUNDED: 'დაბრუნებულია',
    AWAITING_DELIVERY: 'მიწოდებას ელოდება', PENDING_PAYMENT: 'გადახდას ელოდება',
    DONE: 'დადასტურებულია', PENDING: 'მოწმდება', TOPUP: 'შევსება', DEBIT: 'გადახდა',
    HOLD_RELEASE: 'რეზერვის მოხსნა', HOLD: 'რეზერვი', REFUND: 'დაბრუნება',
    OK: 'შემოწმებულია', EMPTY: 'შეთავაზება არ არის', LOADING: 'მოწმდება',
    TIMEOUT: 'პასუხი დაგვიანდა', ERROR: 'პასუხი ვერ მივიღეთ',
    FOUND: 'მოიძებნა', OUT_OF_STOCK: 'მარაგი არასაკმარისია',
    NOT_FOUND: 'ვერ მოიძებნა', UNVERIFIED: 'ძიება სრულად ვერ გადამოწმდა'
};
const errors = {
    INVALID_CODE: 'შეამოწმე ნაწილის კოდის ფორმატი.',
    DUPLICATE_CODE: 'გააერთიანე განმეორებული ნაწილის სტრიქონები.',
    INVALID_QUANTITY: 'რაოდენობა უნდა იყოს 1-დან 100-მდე.',
    INVALID_BUDGET: 'ბიუჯეტი უნდა იყოს დადებითი თანხა.',
    INVALID_DEADLINE: 'ვადა მიუთითე დღეების დადებითი რიცხვით.',
    PART_REQUIRED: 'აუცილებელია ნაწილის კოდის ან დასახელების შევსება.',
    OUT_OF_STOCK: 'მარაგი შეიცვალა. ხელახლა შეარჩიე შეთავაზება.',
    PRICE_CHANGED: 'ფასი შეიცვალა. ხელახლა გადაამოწმე შეთავაზებები.',
    OFFER_UNAVAILABLE: 'არჩეული რაოდენობა ან შეთავაზება მიუწვდომელია.',
    INSUFFICIENT_FUNDS: 'ხელმისაწვდომი ბალანსი არასაკმარისია.',
    PARTIAL_CONSENT_REQUIRED: 'დაადასტურე, რომ თანახმა ხარ ნაწილობრივ შეძენაზე.',
    UNKNOWN_CONSENT_REQUIRED: 'ცალკე დაადასტურე გაურკვეველი თავსებადობა.',
    DEMAND_FILTER_REQUIRED: 'ჩატში გადასატანად შეავიწროვე ფილტრი. ერთი დავალება მაქსიმუმ 200 ნაწილს იტევს.',
    INVALID_DEMAND: 'შეამოწმე ფაილში კოდის, დასახელების, მარკისა და VIN-ის ველები.',
    NETWORK: 'ბექენდთან დაკავშირება ვერ მოხერხდა.'
};
const $ = selector => document.querySelector(selector);
const escape = value => String(value ?? '').replace(/[&<>"']/g, c => ({
    '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'
})[c]);
const money = cents => (Number(cents || 0) / 100).toFixed(2) + ' ₾';
const when = value => value ? new Intl.DateTimeFormat('ka-GE', {
    dateStyle: 'medium', timeStyle: 'medium', timeZone: 'Asia/Tbilisi'
}).format(new Date(value)) : '—';
const seller = id => merchants[id]?.name || id;
const terminal = status => ['COMPLETED', 'PARTIAL', 'FAILED', 'STOPPED'].includes(status);
const draftEmpty = () => ({ description: '', vin: '', budget: null, deadlineDays: null,
    lines: [{ code: '', name: '', quantity: 1 }] });

const state = {
    view: 'home', task: null, draft: draftEmpty(), stage: 'form', search: null, choices: {},
    orders: [], selectedOrder: '', balance: {}, profile: {}, partners: [],
    demands: [], filters: { make: '', vin: '' }, review: null, busy: false,
    chatText: '', expanded: new Set(), editorOpen: true
};
let pollTimer;
let viewVersion = 0;
let draftTimer;
let requestKey = '';

const badge = code => `<span class="tag ${['PAID','COMPLETED','REFUNDED','FOUND','OK'].includes(code) ? 'good' : ['FAILED','STOPPED','OUT_OF_STOCK','NOT_FOUND','ERROR'].includes(code) ? 'bad' : 'warn'}">${escape(labels[code] || code)}</span>`;
const errorMessage = error => {
    $('#notice').textContent = errors[error.code] || error.userMessage || 'მოქმედება ვერ შესრულდა. სცადე ხელახლა.';
};
function feedback(message) {
    const error = new Error(message);
    error.userMessage = message;
    throw error;
}
function sessionId() {
    try { return sessionStorage.getItem('natsilo-active-task'); } catch { return null; }
}
function remember(id) {
    try { sessionStorage.setItem('natsilo-active-task', id); } catch { /* current tab retains the task */ }
}
function partnerCard(id) {
    const merchant = merchants[id];
    const status = state.partners.find(row => row.id === id);
    const contents = `<div class="partner"><span class="partner-logo" style="background:${merchant.color}">${id}</span>
    <div><h3>${merchant.name}</h3><p>პარტნიორი · დემო კატალოგი</p></div></div><hr class="divider">
    <span class="tag ${status?.available ? 'good' : ''}">${status ? (status.available ? 'დემო კატალოგი ხელმისაწვდომია' : 'კავშირი მიუწვდომელია') : 'სატესტო მომწოდებელი'}</span>
    ${merchant.href ? '<p class="hint">ვიზარის შეთავაზებების ნახვა</p>' : '<p class="hint">მარაგი და ფასები მოწმდება ძიებისას.</p>'}`;
    return merchant.href ? `<a class="card partner-link" href="${merchant.href}" target="_blank" rel="noopener noreferrer">${contents}</a>` : `<div class="card">${contents}</div>`;
}
function home() {
    return `<section class="hero"><div><div class="eyebrow" style="color:#9de4ca">ნაწილო · ავტოსერვისის შესყიდვები</div>
    <h2>იპოვე შესაკეთებელი მანქანის ნაწილები რამდენიმე მაღაზიაში.</h2>
    <p>მიუთითე კოდები, შეადარე შეთავაზებები და დაადასტურე შესაძენი სია.</p></div>
    <button class="btn" data-view="agent">გამოიძახე ნაწილო</button></section>
    <div class="section split"><h2>პარტნიორი მომწოდებლები</h2><span class="tag">სატესტო კატალოგები</span></div>
    <div class="cards">${Object.keys(merchants).map(partnerCard).join('')}</div>
    <div class="section split"><h2>შენი სამუშაო სივრცე</h2><button class="btn home-orders" data-view="orders">ჩემი შეკვეთები</button></div>
    <div class="workspace-notes"><div><h3>შეადარე შეთავაზებები</h3><p>ნახე ბრენდი, მერჩანტი, ფასი, მარაგი და მიწოდების დრო.</p></div>
    <div><h3>აკონტროლე ხარჯი</h3><p>გადაამოწმე ბალანსი, დაადასტურე სია და აკონტროლე შეკვეთები.</p></div></div>
    <button class="btn chat-launch" data-view="agent" aria-label="ნაწილოს ჩატის გახსნა">
      <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" aria-hidden="true"><path d="M20 11.5a8 8 0 0 1-8 8H5l1.5-3A8 8 0 1 1 20 11.5Z"/><path d="M8 11.5h8"/></svg>
    </button>`;
}
function form() {
    const draft = state.draft;
    return `<div class="flow-card"><div class="split"><h3>ახალი დავალება ნაწილოსთვის</h3>
    <button class="btn secondary mini" data-action="toggle-editor">${state.editorOpen ? 'დაკეცვა' : 'გაშლა'}</button></div>
    ${state.editorOpen ? `<form id="task-form"><p class="helper">მიუთითე ნაწილის კოდი ან დასახელება. დანარჩენი ველები არასავალდებულოა.</p>
    <label class="field">აღწერა<textarea name="description" maxlength="1500">${escape(draft.description)}</textarea></label>
    <label class="field">VIN ან სამუშაო ნომერი<input name="vin" maxlength="80" value="${escape(draft.vin)}"></label>
    <div>${draft.lines.map((line, i) => `<div class="demand-code-row">
      <input name="code" maxlength="40" aria-label="ნაწილის კოდი ${i+1}" placeholder="კოდი, მაგ. BR-101" value="${escape(line.code)}">
      <input name="name" maxlength="100" aria-label="ნაწილის დასახელება ${i+1}" placeholder="დასახელება" value="${escape(line.name)}">
      <button type="button" class="btn secondary mini" data-action="remove-line" data-id="${i}" aria-label="ნაწილის სტრიქონის წაშლა">×</button>
    </div>`).join('')}</div>
    <div class="form-actions"><button type="button" class="btn secondary mini" data-action="add-line">დაამატე ნაწილი</button>
    <button type="button" class="btn secondary mini" data-view="demands">ატვირთული მოთხოვნები</button></div>
    <label class="field">ბიუჯეტი, ₾<input name="budget" type="number" min="0.01" step="0.01" value="${draft.budget == null ? '' : draft.budget / 100}"></label>
    <label class="field">მიწოდების ვადა დღეებში<input name="deadlineDays" type="number" min="1" max="365" step="1" value="${draft.deadlineDays ?? ''}"></label>
    <div class="form-actions"><button class="btn" type="submit">მოიძიე შეთავაზებები</button></div></form>` : ''}</div>`;
}
function messages() {
    const rows = state.task?.history || [];
    if (!rows.length) return '<div class="empty"><div><h3>გამარჯობა, მე ვარ ნაწილო</h3><p>შეავსე დავალება ან მომწერე კითხვა ნაწილებზე.</p></div></div>';
    return rows.map(row => `<div class="message ${row.role === 'user' ? 'user' : 'agent'}">${escape(row.text)}</div>`).join('');
}
function summary() {
    const task = state.task;
    return `<aside><div class="card"><h3>${task ? 'მიმდინარე დავალება' : 'ახალი დავალება'}</h3>
    ${task ? `<p class="hint order-id">#${escape(task.id)}</p>${badge(task.status)}` : '<p class="hint">შეიყვანე სასურველი ნაწილები.</p>'}
    <p>ხელმისაწვდომია <b>${state.balance.available == null ? '—' : money(state.balance.available)}</b></p>
    ${task && terminal(task.status) ? '<button class="btn secondary mini" data-action="new-task">ახალი დავალება</button>' : ''}
    </div></aside>`;
}
function offerCard(offer, line) {
    const choice = state.choices[line.key];
    const selected = choice?.offerId === offer.id;
    const max = Math.min(100, offer.stock);
    const disabled = max < 1 || offer.compatibility === 'NO' || offer.late;
    return `<div class="offer-table-row ${selected ? 'chosen' : ''}">
    <span class="offer-brand"><span class="offer-initial">${escape(offer.brand?.slice(0,3).toUpperCase() || 'ნ')}</span>
    <span><b>${escape(offer.brand)}</b><small>${escape(seller(offer.merchantId))}</small></span></span>
    <span class="offer-detail"><strong>${escape(offer.name)}</strong><small>არტიკული ${escape(offer.sku || offer.code)}</small>
    <small>${offer.matchType === 'SUBSTITUTE' ? 'ანალოგი' : 'ზუსტი კოდი'}${offer.compatibility === 'UNKNOWN' ? ' · თავსებადობა დაუდასტურებელია' : offer.compatibility === 'NO' ? ' · შეუთავსებელია' : ''}</small></span>
    <span class="offer-delivery">${offer.deliveryDays} დღეში · ${money(offer.shipping)}</span>
    <span class="offer-stock">${offer.stock} ცალი${selected ? `<label><small>რაოდენობა</small>
      <input type="number" min="1" max="${max}" value="${choice.quantity}" data-quantity="${escape(line.key)}" aria-label="რაოდენობა"></label>` : ''}</span>
    <label class="offer-price"><b>${money(offer.unitPrice)}</b><small>ერთ ცალზე</small>
      <input type="radio" name="offer-${escape(line.key)}" data-offer-row="${escape(line.key)}" value="${escape(offer.id)}"
      ${selected ? 'checked' : ''} ${disabled ? 'disabled' : ''}> არჩევა</label></div>`;
}
function chosen() {
    return (state.search?.results || []).flatMap(line => {
        const choice = state.choices[line.key];
        const offer = line.offers.find(row => row.id === choice?.offerId);
        return offer ? [{ ...offer, quantity: choice.quantity }] : [];
    });
}
function selectionTotal(items) {
    const shipping = new Map(items.map(item => [item.merchantId, item.shipping]));
    return items.reduce((sum,item) => sum + item.quantity * item.unitPrice,0) +
        [...shipping.values()].reduce((sum,value) => sum + value,0);
}
function found() {
    const search = state.search || {};
    const lines = search.results || [];
    const items = chosen();
    const total = selectionTotal(items);
    return `<div class="flow-card"><div class="split"><h3>მოძიებული შეთავაზებები</h3>
    ${badge(search.status === 'LOADING' ? 'LOADING' : 'FOUND')}</div>
    ${search.explanation ? `<p class="summary">${escape(search.explanation)}</p>` :
        search.explanationMode === 'UNAVAILABLE' || (search.status === 'DONE' && !state.task?.llmEnabled) ? '<p class="hint">AI განმარტება ამჟამად მიუწვდომელია.</p>' : ''}
    ${lines.map(line => {
        const ordered = [...line.offers].sort((a,b) =>
            Number(a.stock < 1 || a.compatibility === 'NO' || a.late) - Number(b.stock < 1 || b.compatibility === 'NO' || b.late) ||
            a.unitPrice + a.shipping - b.unitPrice - b.shipping || a.deliveryDays - b.deliveryDays);
        const offers = ordered.slice(0, state.expanded.has(line.key) ? 10 : 3);
        return `<section class="offer-group"><div class="group-title"><strong>${escape([line.code,line.name].filter(Boolean).join(' · '))}</strong>
        ${search.status === 'DONE' ? badge(line.outcome || (offers.length ? 'FOUND' : 'NOT_FOUND')) : badge('LOADING')}</div>
        ${offers.length ? `<div class="offer-table"><div class="offer-table-head"><span>ბრენდი · მერჩანტი</span><span>დეტალი · არტიკული</span><span>მიწოდება</span><span>მარაგი</span><span>ფასი</span></div>${offers.map(offer => offerCard(offer,line)).join('')}</div>
          <div class="form-actions">${ordered.length > 3 ? `<button class="btn secondary mini" data-action="expand-offers" data-id="${escape(line.key)}">${state.expanded.has(line.key) ? 'ნაკლების ნახვა' : 'მეტის ნახვა'}</button>` : ''}
          ${state.choices[line.key] ? `<button class="btn secondary mini" data-action="skip" data-id="${escape(line.key)}">არჩევანის მოხსნა</button>` : ''}</div>` : ''}
        <p class="hint">${Object.entries(line.progress || {}).map(([id, value]) => escape(seller(id)) + ' · ' + escape(labels[value.status] || value.status)).join(' / ')}</p></section>`;
    }).join('')}
    <div class="summary">არჩეულია ${items.length}/${lines.length} · ჯამი მიწოდებით <b>${money(total)}</b>
      ${state.draft.budget == null ? '' : ' · ბიუჯეტი ' + money(state.draft.budget)}
      ${state.balance.available == null ? '' : ' · ხელმისაწვდომია ' + money(state.balance.available)}</div>
    <div class="form-actions"><button class="btn" data-action="review" ${search.status !== 'DONE' || !items.length ? 'disabled' : ''}>ნაწილების შეძენა</button>
      <button class="btn danger" data-action="stop">დავალების უარყოფა</button>
      <button class="btn secondary" data-action="edit">დავალების რედაქტირება</button></div></div>`;
}
function review() {
    const r = state.review;
    const over = r.overBudgetBy > 0;
    const incompatible = chosen().some(offer => offer.compatibility === 'UNKNOWN');
    return `<div class="flow-card"><div class="split"><h3>შესყიდვის დადასტურება</h3>${badge('AWAITING_CONSENT')}</div>
    ${r.groups.map(group => `<div class="offer-group"><h4>${escape(seller(group.merchantId))}</h4>
      ${group.lines.map(line => `<div class="item"><div><strong>${escape(line.name)}</strong><small>${escape(line.sku || line.code)} × ${line.quantity}</small></div><b>${money(line.unitPrice * line.quantity)}</b></div>`).join('')}
      <p class="hint">მიწოდება ${money(group.shipping)} · კალათა ${money(group.total)}</p></div>`).join('')}
    <div class="summary">ჯამი <b>${money(r.total)}</b> · ხელმისაწვდომია ${money(r.available)}</div>
    ${r.shortfall ? `<div class="notice">ბალანსს აკლია ${money(r.shortfall)}.</div><button class="btn secondary mini" data-view="profile">ბალანსის შევსება</button>` : ''}
    ${over ? `<p class="notice">ბიუჯეტს აჭარბებს ${money(r.overBudgetBy)}-ით. შეცვალე ბიუჯეტი დავალებაში და ხელახლა მოძებნე.</p>` : ''}
    ${r.missingCodes.length ? `<p>ამ ეტაპზე გამოტოვებულია ${r.missingCodes.map(escape).join(', ')}.</p>
      <label class="choice"><input type="checkbox" id="partial-consent"> ვადასტურებ ნაწილობრივ შეძენას</label>` : ''}
    ${incompatible ? '<label class="choice"><input type="checkbox" id="unknown-consent"> ვადასტურებ დაუდასტურებელი თავსებადობის შეთავაზებას</label>' : ''}
    <label class="choice"><input type="checkbox" id="consent"> ვადასტურებ ზემოთ მოცემულ სიას და თანხას.</label>
    <div class="form-actions"><button class="btn" data-action="approve" ${r.shortfall || over ? 'disabled' : ''}>დადასტურება და შეძენა</button>
    <button class="btn secondary" data-action="back-results">შეთავაზებებთან დაბრუნება</button><button class="btn danger" data-action="stop">დავალების უარყოფა</button></div>
  </div>`;
}
function progress() {
    const task = state.task;
    return `<div class="flow-card"><div class="split"><h3>შესყიდვის მდგომარეობა</h3>${badge(task.status)}</div>
    ${(task.orders || []).map(order => `<div class="item"><strong>${escape(seller(order.merchantId))}</strong>${badge(order.paymentStatus)}</div>`).join('')}
    <div class="form-actions"><button class="btn" data-view="orders">შეკვეთების ნახვა</button>
    ${terminal(task.status) ? '<button class="btn secondary" data-action="new-task">ახალი დავალება</button>' : '<button class="btn danger" data-action="stop">დარჩენილი შესყიდვების შეჩერება</button>'}
    </div></div>`;
}
function agent() {
    const panel = { form, found, review, progress }[state.stage];
    return `<div class="chat-shell"><div class="conversation"><div class="conversation-head"><strong>ნაწილო · აგენტის ჩატი</strong>
    <span class="tag good">დემო</span></div><div class="messages" id="messages">${messages()}</div>${panel()}
    <form class="composer" id="chat-form"><input name="message" maxlength="1500" aria-label="მიწერე ნაწილოს" placeholder="მიწერე ნაწილოს" value="${escape(state.chatText)}">
      <button class="btn" type="submit">გაგზავნა</button></form></div>${summary()}</div>`;
}
function orders() {
    if (!state.orders.length) return '<div class="empty"><div><h3>შეკვეთები ჯერ არ გაქვს</h3><button class="btn" data-view="agent">ნაწილოს გახსნა</button></div></div>';
    const groups = new Map();
    for (const order of state.orders) {
        const key = order.taskId || order.correlationId;
        if (!groups.has(key)) groups.set(key, []);
        groups.get(key).push(order);
    }
    return `<div class="orders">${[...groups].map(([taskId, rows]) => `<section class="feature">
    <h2 class="order-id">დავალება #${escape(taskId)}</h2>
    ${rows[0].taskRequest ? `<p>მოთხოვნილი ნაწილები · ${(rows[0].taskRequest.lines || []).map(line => escape([line.code,line.name].filter(Boolean).join(' · ')) + ' × ' + line.quantity).join(', ')}</p>
      ${rows[0].taskRequest.vin ? `<p>VIN ან სამუშაო ნომერი · ${escape(rows[0].taskRequest.vin)}</p>` : ''}
      ${rows[0].taskRequest.description ? `<p>${escape(rows[0].taskRequest.description)}</p>` : ''}
      ${rows[0].taskRequest.budget != null ? `<p>ბიუჯეტი · ${money(rows[0].taskRequest.budget)}</p>` : ''}
      ${rows[0].taskRequest.deadlineDays ? `<p>მიღების ვადა · ${escape(rows[0].taskRequest.deadlineDays)} დღე</p>` : ''}` : ''}
    <div class="orders">${rows.map(order => `<article class="order"><div class="split"><h3>${escape(seller(order.merchantId))}</h3>${badge(order.paymentStatus)}</div>
      <p class="hint order-id">შეკვეთა #${escape(order.id)}${order.transactionId ? ' · ტრანზაქცია #' + escape(order.transactionId) : ''}</p>
      <p><span class="paid-date">${order.paidAtSource === 'STATUS_CONFIRMATION' ? 'გადახდის დადასტურება' : 'გადახდის თარიღი და დრო'} · ${when(order.paidAt)}</span></p>
      <p class="hint">შეიქმნა ${when(order.createdAt)} · ჯამი ${money(order.total)} · მიწოდება ${money(order.shipping)}</p>
      ${order.lines.map(line => `<div class="item"><div><strong>${escape(line.name || line.code)}</strong>
        <small>${escape(line.sku || line.code)} · ${escape(line.brand)} · ${line.quantity} ცალი${line.matchType === 'SUBSTITUTE' ? ' · ანალოგი' : ''}</small>
        ${line.deliveryDays ? `<small>სავარაუდო მიწოდება ${escape(line.deliveryDays)} დღეში${line.compatibility === 'UNKNOWN' ? ' · თავსებადობა დაუდასტურებელია' : ''}</small>` : ''}
        ${line.requestedName ? `<small>მოთხოვნილი იყო ${escape(line.requestedName)}</small>` : ''}</div><b>${money(line.unitPrice * line.quantity)}</b></div>`).join('')}
      ${order.paymentStatus === 'PAID' ? `<p>${badge(order.deliveryStatus)}</p>` : ''}
      <button class="btn secondary mini" data-action="order-details" data-id="${escape(order.id)}">სტატუსის ისტორია</button>
      ${state.selectedOrder === order.id ? `<ol>${(order.events || []).map(event => `<li>${when(event.at)} · ${escape(labels[event.type] || event.type)}</li>`).join('')}</ol>
        <p class="hint">ბოლოს შემოწმდა ${when(order.lastCheckedAt)}</p>
        ${order.paymentStatus === 'PAID' ? `<button class="btn danger mini" data-action="refund" data-id="${escape(order.id)}">თანხის დაბრუნების მოთხოვნა</button>` : ''}` : ''}
      </article>`).join('')}</div></section>`).join('')}</div>`;
}
function profile() {
    const balance = state.balance;
    return `<div class="feature"><div class="split"><div><h2>${escape(state.profile.name || 'ავტოსერვისი')}</h2><p>სატესტო პროფილი</p></div><span class="avatar">NJ</span></div>
    <hr class="divider"><h3>ბალანსი</h3><div class="cards">${[['ხელმისაწვდომი','available'],['რეზერვირებული','reserved'],['დახარჯული','spent'],['შევსება მოწმდება','pending']]
        .map(([name,key])=>`<div class="card"><h3>${name}</h3><strong>${balance[key] == null ? '—' : money(balance[key])}</strong></div>`).join('')}</div>
    <form id="topup-form" class="form-actions"><label class="field">დემო ბალანსის შევსება, ₾<input name="amount" type="number" step="0.01" min="0.01" required></label>
      <button class="btn">შეავსე ბალანსი</button></form></div><div class="section"><h2>ბალანსის მოძრაობები</h2>
      ${(balance.movements || []).slice().reverse().map(row => `<div class="item"><div><strong>${escape(labels[row.type] || row.type)}</strong><small>${when(row.at)}</small></div><b>${money(row.amount)}</b>${badge(row.status)}
        ${row.type === 'TOPUP' && row.status === 'PENDING' ? `<button class="btn secondary mini" data-action="settle" data-id="${escape(row.id)}">დემო შევსების დადასტურება</button>` : ''}</div>`).join('')}</div>`;
}
function demands() {
    return `<div class="feature"><h2>მოთხოვნების სია</h2>
    <label class="upload-box"><strong>ატვირთე Excel ან CSV</strong><span>კოდი ან დასახელება. სურვილისამებრ მიუთითე მარკა და VIN.</span>
      <input id="demand-file" type="file" accept=".xlsx,.csv"></label>
    <form class="form-actions demand-filters" id="demand-filters">
      <label class="field">მარკა<input name="make" maxlength="80" value="${escape(state.filters.make)}"></label>
      <label class="field">VIN<input name="vin" maxlength="80" value="${escape(state.filters.vin)}"></label>
      <button class="btn secondary">გაფილტვრა</button>
      <button type="button" class="btn" data-action="transfer">ნაწილოსთან გადატანა</button>
    </form></div><div class="section"><h2>ბოლო 50 შესატყვისი ნაწილი</h2>
    ${state.demands.length ? state.demands.map(item => `<div class="item"><div><strong>${escape(item.name || item.code)}</strong>
      <small>${[item.code,item.make,item.vin,item.filename].filter(Boolean).map(escape).join(' · ')}</small></div><span>${when(item.uploadedAt)}</span></div>`).join('') : '<p>შესაბამისი ნაწილი ჯერ არ ჩანს.</p>'}</div>`;
}

function render() {
    const title = pages[state.view].label;
    const nav = Object.entries(pages).map(([id,page]) => `<button class="${id === state.view ? 'active' : ''}" data-view="${id}" ${id === state.view ? 'aria-current="page"' : ''}><span>${page.icon}</span> ${page.label}</button>`).join('');
    $('#nav').innerHTML = nav;
    $('#mobile-nav').innerHTML = nav;
    $('#heading').textContent = title;
    $('#wallet-balance').textContent = state.balance.available == null ? '—' : money(state.balance.available);
    $('#order-count').textContent = state.orders.length ? `(${state.orders.length})` : '';
    $('#content').innerHTML = ({ home,agent,orders,profile,demands })[state.view]();
    const messages = $('#messages');
    if (messages) messages.scrollTop = messages.scrollHeight;
}
function readDraft() {
    const form = $('#task-form');
    if (!form) return state.draft;
    const fields = new FormData(form);
    const codes = fields.getAll('code'), names = fields.getAll('name');
    const budget = fields.get('budget'), deadline = fields.get('deadlineDays');
    state.draft = {
        ...state.draft, description: fields.get('description').trim(), vin: fields.get('vin').trim(),
        budget: budget === '' ? null : Math.round(Number(budget) * 100),
        deadlineDays: deadline === '' ? null : Number(deadline),
        lines: codes.map((code,i) => ({ code: code.trim().toUpperCase(), name: names[i].trim(), quantity: state.draft.lines[i]?.quantity || 1 }))
    };
    return state.draft;
}
async function refreshBalance() { state.balance = await api.balance(); }
async function openTask(id) {
    if (!id) {
        state.task = null;
        state.stage = 'form';
        return;
    }
    let task;
    try { task = await api.task(id); }
    catch (error) {
        if (error.status === 404) { remember(''); return openTask(null); }
        throw error;
    }
    state.task = task;
    remember(task.id);
    state.choices = {};
    state.expanded.clear();
    state.draft = task.draft?.lines?.length ? task.draft : draftEmpty();
    state.search = task.search || null;
    if (task.confirmed || terminal(task.status)) state.stage = 'progress';
    else state.stage = state.search && !task.draftDirty ? 'found' : 'form';
}
async function go(view, push = true) {
    readDraft();
    clearTimeout(pollTimer);
    const version = ++viewVersion;
    state.view = view;
    if (push) history.pushState({}, '', view === 'agent' && state.task
        ? '/chat/' + encodeURIComponent(state.task.id) : pages[view].path);
    if (view === 'agent') {
        const id = pathTask();
        if (!state.task || (id && id !== state.task.id)) await openTask(id || sessionId());
        if (state.stage === 'review' && state.review?.shortfall) {
            state.review = await api.review(state.task.id);
            requestKey = crypto.randomUUID();
        }
    }
    if (view === 'orders') state.orders = await api.orders();
    if (view === 'profile') [state.balance,state.profile] = await Promise.all([api.balance(),api.me()]);
    if (view === 'demands') state.demands = await api.demands(state.filters);
    if (version !== viewVersion) return;
    render();
    schedulePoll();
}
function pathTask() { return location.pathname.match(/^\/chat\/([a-f0-9-]{36})$/)?.[1]; }
function currentView() {
    return Object.keys(pages).find(view => pages[view].path === location.pathname) ||
        (pathTask() ? 'agent' : location.pathname === '/balance' ? 'profile' : 'home');
}
async function ensureTask() {
    if (!state.task) {
        state.task = await api.create();
        remember(state.task.id);
    }
    return state.task.id;
}
function schedulePoll() {
    clearTimeout(pollTimer);
    const agentPending = state.view === 'agent' && state.task && (state.stage === 'found' ||
        (state.stage === 'progress' && !terminal(state.task.status)));
    const ordersPending = state.view === 'orders' && state.orders.some(order => ['CREATED','PAYMENT_PENDING','REFUND_PENDING'].includes(order.paymentStatus));
    if (agentPending || ordersPending) pollTimer = setTimeout(poll, 1000);
}
async function poll() {
    const view = state.view;
    const version = viewVersion;
    const taskId = state.task?.id;
    try {
        if (state.busy) return;
        if (view === 'orders') {
            const result = await api.orders();
            if (viewVersion !== version) return;
            state.orders = result;
            await refreshBalance();
            if (viewVersion !== version) return;
            render();
        } else if (view === 'agent' && taskId) {
            if (state.stage === 'found') {
                const result = await api.search(taskId);
                if (viewVersion !== version || state.task?.id !== taskId || state.stage !== 'found' || state.busy) return;
                if (JSON.stringify(result) !== JSON.stringify(state.search)) {
                    state.search = result;
                    if ($('#chat-form')) state.chatText = $('#chat-form').elements.message.value;
                    render();
                }
                if (result.status === 'DONE' && (result.explanationMode || !state.task.llmEnabled)) return;
            } else if (state.stage === 'progress') {
                const task = await api.task(taskId);
                if (viewVersion !== version || state.task?.id !== taskId || state.busy) return;
                state.task = task;
                await refreshBalance();
                if (viewVersion !== version || state.task?.id !== taskId) return;
                render();
            }
        }
    } catch (error) { errorMessage(error); }
    finally {
        const finished = view === 'agent' && state.stage === 'found' && state.search?.status === 'DONE' &&
            (state.search.explanationMode || !state.task?.llmEnabled);
        if (viewVersion === version && !finished) schedulePoll();
    }
}
async function search() {
    const draft = readDraft();
    const lines = draft.lines.filter(line => line.code || line.name);
    if (!lines.length) feedback('აუცილებელია ნაწილის კოდის ან დასახელების შევსება.');
    const id = await ensureTask();
    state.search = await api.startSearch(id,{...draft,lines});
    state.draft = {...draft,lines};
    state.choices = {};
    state.expanded.clear();
    state.stage = 'found';
}
async function showReview() {
    const id = state.task.id;
    const partial = chosen().length < state.search.results.length;
    await api.selection(id,state.choices,partial);
    state.review = await api.review(id);
    requestKey = crypto.randomUUID();
    state.stage = 'review';
}
async function approve() {
    if (!$('#consent')?.checked) feedback('მონიშნე საბოლოო სიის დადასტურება.');
    const partialConsent = Boolean($('#partial-consent')?.checked);
    const unknownConsent = Boolean($('#unknown-consent')?.checked);
    if ($('#partial-consent') && !partialConsent) feedback(errors.PARTIAL_CONSENT_REQUIRED);
    if ($('#unknown-consent') && !unknownConsent) feedback(errors.UNKNOWN_CONSENT_REQUIRED);
    try {
        state.task = await api.confirm(state.task.id,{ reviewId:state.review.reviewId,idempotencyKey:requestKey,partialConsent,unknownConsent });
        state.stage = 'progress';
    } catch (error) {
        if (['OUT_OF_STOCK','PRICE_CHANGED','DEADLINE_UNAVAILABLE'].includes(error.code)) {
            state.search = await api.search(state.task.id);
            state.choices = {};
            state.stage = 'found';
            render();
            schedulePoll();
        }
        throw error;
    }
}
async function newTask(lines = draftEmpty().lines, vin = '') {
    if (state.task?.confirmed && !terminal(state.task.status)) feedback('ახალი დავალების დაწყებამდე დაასრულე მიმდინარე შესყიდვა.');
    const draft = { ...draftEmpty(), lines, vin };
    const task = await api.create();
    await api.draft(task.id,draft);
    state.task = task;
    remember(task.id);
    state.draft = draft;
    state.choices = {};
    state.stage = 'form';
    state.search = null;
    state.chatText = '';
    await go('agent');
}
async function transfer() {
    const form = $('#demand-filters');
    state.filters = { make:form.elements.make.value.trim(),vin:form.elements.vin.value.trim() };
    const rows = await api.transferDemands(state.filters);
    if (!rows.length) feedback('გადასატანი ნაწილი ვერ მოიძებნა.');
    const vins = [...new Set(rows.map(row => row.vin).filter(Boolean))];
    if (vins.length > 1) feedback('აირჩიე ერთი VIN, რომ დავალება ერთი მანქანისთვის შეიქმნას.');
    const lines = new Map();
    for (const row of rows) {
        const key = row.code || '@' + row.name.toLowerCase();
        const existing = lines.get(key);
        if (existing) existing.quantity++;
        else lines.set(key,{ code:row.code,name:row.name,quantity:1 });
    }
    if ([...lines.values()].some(line => line.quantity > 100)) feedback('ერთი ნაწილის მაქსიმალური რაოდენობაა 100. შეავიწროვე ფილტრი.');
    await newTask([...lines.values()],vins[0] || '');
}
async function act(action,id) {
    switch (action) {
        case 'add-line':
            readDraft();
            if (state.draft.lines.length >= 200) feedback('ერთ დავალებაში მაქსიმუმ 200 ნაწილია.');
            state.draft.lines.push({ code:'',name:'',quantity:1 });
            break;
        case 'remove-line':
            readDraft();
            state.draft.lines.splice(Number(id),1);
            if (!state.draft.lines.length) state.draft.lines = draftEmpty().lines;
            break;
        case 'toggle-editor': readDraft();state.editorOpen = !state.editorOpen;break;
        case 'edit': state.stage = 'form';state.editorOpen = true;break;
        case 'skip': delete state.choices[id];break;
        case 'expand-offers': if (state.expanded.has(id)) state.expanded.delete(id);else state.expanded.add(id);break;
        case 'review': await showReview();break;
        case 'back-results': state.stage = 'found';break;
        case 'approve': await approve();break;
        case 'stop': state.task = await api.stop(state.task.id);state.stage = 'progress';await refreshBalance();break;
        case 'new-task': await newTask();break;
        case 'order-details': state.selectedOrder = state.selectedOrder === id ? '' : id;break;
        case 'refund': await api.refund(id);state.orders = await api.orders();await refreshBalance();break;
        case 'settle': state.balance = await api.settle(id);break;
        case 'transfer': await transfer();break;
    }
}
async function perform(operation) {
    if (state.busy) return;
    state.busy = true;
    $('#notice').textContent = '';
    if ($('#chat-form')) state.chatText = $('#chat-form').elements.message.value;
    const focused = document.activeElement;
    const lock = focused instanceof HTMLButtonElement && !focused.disabled;
    if (lock) focused.disabled = true;
    try { await operation();render(); }
    catch (error) { errorMessage(error); }
    finally {
        if (lock && focused.isConnected) focused.disabled = false;
        state.busy = false;
        schedulePoll();
    }
}
document.addEventListener('click', event => {
    const view = event.target.closest('[data-view]');
    const action = event.target.closest('[data-action]');
    if (view) perform(() => go(view.dataset.view));
    else if (action) perform(() => act(action.dataset.action,action.dataset.id));
});
document.addEventListener('submit', event => {
    const form = event.target;
    event.preventDefault();
    if (form.id === 'task-form') perform(search);
    if (form.id === 'chat-form') perform(async () => {
        const text = state.chatText.trim();
        if (!text) return;
        const id = await ensureTask();
        await api.chat(id,text);
        state.task = await api.task(id);
        state.chatText = '';
    });
    if (form.id === 'topup-form') perform(async () => {
        await api.topup(Math.round(Number(form.elements.amount.value) * 100));
        await refreshBalance();
    });
    if (form.id === 'demand-filters') perform(async () => {
        state.filters = { make:form.elements.make.value.trim(),vin:form.elements.vin.value.trim() };
        state.demands = await api.demands(state.filters);
    });
});
document.addEventListener('input', event => {
    if (!event.target.closest('#task-form')) return;
    readDraft();
    clearTimeout(draftTimer);
    const id = state.task?.id;
    const draft = structuredClone(state.draft);
    if (id) draftTimer = setTimeout(() => {
        if (state.task?.id === id && state.stage === 'form' && !state.busy) api.draft(id,draft).catch(errorMessage);
    },300);
});
document.addEventListener('change', event => {
    const input = event.target;
    if (input.dataset.offerRow) perform(async () => {
        const line = state.search.results.find(row => row.key === input.dataset.offerRow);
        const offer = line.offers.find(row => row.id === input.value);
        state.choices[line.key] = { offerId:offer.id,quantity:Math.min(100,offer.stock,line.quantity) };
    });
    if (input.dataset.quantity) perform(async () => {
        const line = state.search.results.find(row => row.key === input.dataset.quantity);
        const choice = state.choices[line.key];
        const offer = line.offers.find(row => row.id === choice.offerId);
        const quantity = Math.max(1,Math.min(Math.trunc(Number(input.value)) || 1,offer.stock,100));
        choice.quantity = quantity;
    });
    if (input.id === 'demand-file' && input.files[0]) perform(async () => {
        const file = input.files[0];
        let items;
        try { items = await readDemand(file); } catch (error) { feedback(error.message); }
        await api.uploadDemand({ filename:file.name,items });
        state.demands = await api.demands(state.filters);
    });
});
addEventListener('popstate', () => perform(() => go(currentView(),false)));
render();
perform(async () => {
    await go(currentView(),false);
    const results = await Promise.allSettled([refreshBalance(),api.partners().then(rows => { state.partners = rows; })]);
    if (results[0].status === 'rejected') errorMessage(results[0].reason);
});
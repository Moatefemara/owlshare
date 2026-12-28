'use strict'
const { html, render, useState, useEffect, useRef, useMemo } = htmPreact

// ---- the way to the engine: a bridge on the phone, a local address on the laptop

const listeners = new Set()
let S = null
const waiting = new Map()
let calls = 0
const owl = window.owl = {
  state(s) { S = typeof s === 'string' ? JSON.parse(s) : s; listeners.forEach(f => f(S)) },
  back(id, r) { const f = waiting.get(id); waiting.delete(id); if (f) f(typeof r === 'string' ? JSON.parse(r) : r) },
  /** The phone's back button. Says whether there was something to close. */
  up() { if (sheets.length) { close_(); return true } if (tab !== 'home') { go('home'); return true } return false },
  toast(t) { say(t) },
  told(w) { say(WHY[w] || w) },
  offer() { go('home') },
  text(t) { shut(); open_('text', { t }) },
  goto(t) { shut(); go(t) },
}
const KEY = (location.hash.match(/k=(\w+)/) || [])[1] || ''
async function raw(word, a) {
  if (window.Owl) return new Promise(f => { const id = ++calls; waiting.set(id, f); window.Owl.post(id, word, JSON.stringify(a || {})) })
  const r = await fetch('/api/' + word, { method: 'POST', headers: { 'x-owl': KEY }, body: JSON.stringify(a || {}) })
  return r.json()
}
async function ask(word, a, quiet) {
  let r
  try { r = await raw(word, a) } catch (e) { r = { ok: false, why: 'gone' } }
  if (!r.ok && !quiet) say(WHY[r.why] || WHY.error)
  return r
}
if (!window.Owl) {
  const es = new EventSource('/events?k=' + KEY)
  es.onmessage = e => owl.state(e.data)
  es.onerror = () => { if (S && es.readyState === 2) say('البرنامج اتقفل. افتحه تاني.') }
}
const thumb = key => (window.Owl ? 'https://owl.local/thumb?k=' : '/thumb?t=' + KEY + '&k=') + encodeURIComponent(key)

// ---- words

const WHY = {
  reach: 'مقدرتش أوصل للجهاز. اتأكد إن OWLSHARE مفتوح عليه، أو اعمل وصلة مباشرة.',
  walls: 'الشبكة دي مش بتخلي الأجهزة توصل لبعض. اعمل وصلة مباشرة أو استخدم كابل USB.',
  other: 'الجهاز اللي رد مش هو اللي على الكود. افتح كود جديد وامسحه.',
  away: 'الجهاز التاني مش ظاهر. افتح OWLSHARE عليه وجرّب تاني.',
  code: 'الكود ده مش من OWLSHARE. راجعه وجرّب تاني.', address: 'العنوان مش مظبوط. شكله زي 192.168.1.5',
  join: 'مقدرتش أدخل على الوصلة المباشرة. قرّب الجهازين من بعض وجرّب تاني.',
  nothing: 'اختار حاجة الأول.', gone: 'الملفات دي مبقتش في مكانها.', closed: 'الفولدر ده مقفول ومش بيتفتح.',
  lost: 'الاتصال اتقطع ومرجعش.', restart: 'البرنامج اتقفل قبل ما تخلص.', space: 'المساحة خلصت على الجهاز اللي بيستلم.',
  fat: 'فيه ملف أكبر من 4 جيجا، والمكان ده نوعه FAT32 ومش بيقبل أكبر من كده. اختار مكان حفظ تاني.',
  write: 'مقدرتش أكتب في مكان الحفظ. اختار مكان تاني من الإعدادات.', read: 'مقدرتش أقرا الملفات.', empty: 'مفيش حاجة تتبعت.', memory: 'العدد كبير جدًا على ذاكرة الجهاز. ابعته على دفعات.',
  bad: 'القايمة وصلت ناقصة. ابعت تاني.', busy: 'الجهاز التاني عليه طلبات كتير.', me: 'إنت وقفته.', peer: 'الطرف التاني وقفه.', user: 'الطرف التاني رفض.',
  wifi: 'افتح الواي فاي الأول، وبعدها جرّب تاني.', perm: 'محتاج إذن الأجهزة القريبة عشان أعمل الوصلة.', place: 'افتح الموقع (GPS) على الموبايل، ده شرط أندرويد هنا للوصلة المباشرة.',
  no: 'الجهاز ده مقدرش يعمل وصلة مباشرة. استخدم نقطة اتصال الموبايل أو كابل USB.', noapp: 'مفيش تطبيق على الجهاز بيفتح النوع ده.', card: 'الجهاز ده مفيهوش واي فاي.', admin: 'محتاج موافقة ويندوز عشان الخطوة دي.',
  hot: 'ويندوز مقدرش يشغّل نقطة الاتصال. شغّل الوصلة المباشرة من الموبايل، أو وصّل اللابين بكابل نت.',
  error: 'حصلت مشكلة. جرّب تاني.',
}
// A Latin tail such as "2.dwg" stays in one piece inside an Arabic name.
const nm = m => { const n = String(m).replace(/[\u202a-\u202e\u2066-\u2069]/g, ''); return /[\u0590-\u08ff]/.test(n) ? n.replace(/[0-9A-Za-z_()\-]+\.[A-Za-z0-9]+$/, '\u2066$&\u2069') : n }
const sizeOf = b => { b = +b || 0; const u = ['بايت', 'كيلو', 'ميجا', 'جيجا', 'تيرا']; let i = 0; while (b >= 1000 && i < 4) { b /= 1000; i++ } return `${b >= 100 || i === 0 ? Math.round(b) : b >= 10 ? b.toFixed(1) : b.toFixed(2)} ${u[i]}` }
const rateOf = b => sizeOf(b) + '/ث'
const many = (n, one, two, few, lots) => n === 1 ? one : n === 2 ? two : n % 100 >= 3 && n % 100 <= 10 ? `${n} ${few}` : `${n.toLocaleString('en')} ${lots}`
const filesOf = n => n === 0 ? 'من غير ملفات' : many(n, 'ملف واحد', 'ملفين', 'ملفات', 'ملف')
const thingsOf = n => many(n, 'حاجة واحدة', 'حاجتين', 'حاجات', 'حاجة')
const timeOf = s => { s = Math.max(1, Math.round(s)); if (s < 60) return many(s, 'ثانية', 'ثانيتين', 'ثواني', 'ثانية'); const m = Math.round(s / 60); if (m < 60) return many(m, 'دقيقة', 'دقيقتين', 'دقايق', 'دقيقة'); const h = Math.floor(m / 60); return many(h, 'ساعة', 'ساعتين', 'ساعات', 'ساعة') + (m % 60 ? ` و${many(m % 60, 'دقيقة', 'دقيقتين', 'دقايق', 'دقيقة')}` : '') }
const whenOf = t => { const d = new Date(t), n = new Date(), h = d.toLocaleTimeString('ar-EG-u-nu-latn', { hour: 'numeric', minute: '2-digit' }); return d.toDateString() === n.toDateString() ? h : d.toLocaleDateString('ar-EG-u-nu-latn', { day: 'numeric', month: 'long' }) + '، ' + h }
const ROAD = { wifi: 'واي فاي', direct: 'وصلة مباشرة', usb: 'كابل USB', wire: 'كابل نت' }

// ---- pictures

const P = {
  phone: 'M8 3h8a1.6 1.6 0 0 1 1.6 1.6v14.8A1.6 1.6 0 0 1 16 21H8a1.6 1.6 0 0 1-1.6-1.6V4.6A1.6 1.6 0 0 1 8 3zM11 18h2', laptop: 'M5.5 5h13A1.5 1.5 0 0 1 20 6.5V15H4V6.5A1.5 1.5 0 0 1 5.5 5zM2.5 18.5h19', web: 'M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18zM3 12h18M12 3c3 3 3 15 0 18M12 3c-3 3-3 15 0 18',
  home: 'M4 11l8-7 8 7M6 9.5V20h12V9.5', move: 'M4 8h14M14 4l4 4-4 4M20 16H6M10 12l-4 4 4 4', cog: 'M4 7h10M18 7h2M4 17h2M10 17h10M16 4.6a2.4 2.4 0 1 0 0 4.8 2.4 2.4 0 0 0 0-4.8zM8 14.6a2.4 2.4 0 1 0 0 4.8 2.4 2.4 0 0 0 0-4.8z',
  x: 'M6 6l12 12M18 6L6 18', back: 'M9 5l7 7-7 7', next: 'M15 5l-7 7 7 7', plus: 'M12 5v14M5 12h14', ok: 'M5 12.5l4.5 4.5L19 7.5', qr: 'M4 4h6v6H4zM14 4h6v6h-6zM4 14h6v6H4zM14 14h2v2h-2zM18 14h2M14 18v2M18 18h2v2', cam: 'M4 8h3l2-3h6l2 3h3v11H4zM12 10a3.4 3.4 0 1 0 0 6.8 3.4 3.4 0 0 0 0-6.8z',
  file: 'M7 3h7l4 4v14H7zM14 3v4h4', dir: 'M3.5 6.5A1.5 1.5 0 0 1 5 5h4.5l2 2.5H19A1.5 1.5 0 0 1 20.5 9v8.5A1.5 1.5 0 0 1 19 19H5a1.5 1.5 0 0 1-1.5-1.5z', pic: 'M5 5h14v14H5zM5 16l4-4 3 3 3-3 4 4M9 8.6a.6.6 0 1 0 0 1.2.6.6 0 0 0 0-1.2z', vid: 'M4 6h11v12H4zM15 11l5-3v8l-5-3', snd: 'M9 18V6l10-2v12M9 18a2.4 2.4 0 1 1-4.8 0A2.4 2.4 0 0 1 9 18zM19 16a2.4 2.4 0 1 1-4.8 0 2.4 2.4 0 0 1 4.8 0z',
  app: 'M5 5h5.5v5.5H5zM13.500 5H19v5.500h-5.500zM5 13.500h5.500V19H5zM13.500 13.500H19V19h-5.500z', doc: 'M7 3h7l4 4v14H7zM14 3v4h4M10 12h5M10 16h5', zip: 'M7 3h10v18H7zM12 3v3M12 8v2M12 12v2M11 16h2v2h-2z', txt: 'M5 6h14M5 11h14M5 16h9',
  pause: 'M9 5v14M15 5v14', play: 'M8 5l11 7-11 7z', stop: 'M6.500 6.500h11v11h-11z', again: 'M19 12a7 7 0 1 1-2.200-5.100M17 3v4h-4', bolt: 'M13 3L5 13.500h6L10 21l8-10.500h-6z', usb: 'M12 20V5M12 5l-2.500 3h5zM12 15l-4-2.500V10M12 13l4-2.500V8.500M12 20a.500.500 0 1 0 0-1', wifi: 'M4.500 10a11 11 0 0 1 15 0M7.500 13.300a6.700 6.700 0 0 1 9 0M12 18h.01',
  wire: 'M7 4h10v7H7zM10 11v4M14 11v4M12 15v6M10 4v3M14 4v3', lock: 'M6 11h12v9H6zM8.500 11V8a3.500 3.500 0 0 1 7 0v3', info: 'M12 3.500a8.500 8.500 0 1 0 0 17 8.500 8.500 0 0 0 0-17zM12 11v5M12 8h.01', bin: 'M5 7h14M9 7V4h6v3M7 7l1 13h8l1-13', share: 'M12 15V4M8 7.500L12 4l4 3.500M5 13v7h14v-7', shield: 'M12 3l7 3v5c0 5-3 8-7 10-4-2-7-5-7-10V6z', edit: 'M5 19l1-4L16 5l3 3L9 18z', eye: 'M3 12c4-7 14-7 18 0-4 7-14 7-18 0zM12 9.200a2.800 2.800 0 1 0 0 5.600 2.800 2.800 0 0 0 0-5.600z', copy: 'M9 9h10v11H9zM5 15V4h10', down: 'M12 4v11M8 11.500l4 3.500 4-3.500M5 19h14', up: 'M12 15V4M8 7.500l4-3.500 4 3.500M5 19h14', send: 'M12 19V6M7 10.500L12 5.500l5 5',
}
const I = ({ n, c }) => html`<svg class=${'i ' + (c || '')} viewBox="0 0 24 24" aria-hidden="true"><path d=${P[n] || P.file} /></svg>`
const devIcon = t => t === 'laptop' ? 'laptop' : t === 'web' ? 'web' : 'phone'

// The mark, in the layers that move: the lattice stays, the gaze wanders, the lids close, the two plates go round.
const Owl = () => html`<span class="mk" aria-hidden="true"><img src="iris.png" alt=""/><span class="eye"><img src="pupil.png" alt=""/></span><span class="lids"><i class="lid"></i><i class="low"></i></span><img class="round" src="blades.png" alt=""/></span>`

// ---- moving around

let tab = 'home', sheets = [], note = '', noteAt = 0, noteBack = null, redraw = () => { }
const go = t => { tab = t; redraw() }
const open_ = (n, p) => { sheets = [...sheets, { n, p: p || {} }]; redraw() }
const close_ = () => { sheets = sheets.slice(0, -1); redraw() }
const shut = () => { sheets = []; redraw() }
let noteT
const say = (t, back) => { note = t; noteBack = back || null; noteAt++; clearTimeout(noteT); noteT = setTimeout(() => { note = ''; redraw() }, back ? LATER : 3200 + t.length * 45); redraw() }
// What a swipe does waits a few seconds, so that it can be taken back.
const LATER = 5000, gone = new Set()
const later = (ids, t, act, back) => {
  ids.forEach(i => gone.add(i))
  const free = () => { ids.forEach(i => gone.delete(i)); redraw() }
  const go = setTimeout(async () => { await act(); setTimeout(free, 1500) }, LATER + 200)
  say(t, () => { clearTimeout(go); if (back) back(); free(); note = ''; redraw(); feel(0) })
}
const stopIt = j => { const run = j.state === 'run'; if (run) ask('pause', { id: j.id, on: true }, true); later([j.id], 'النقل هيقف.', () => ask('stop', { id: j.id }, true), () => { if (run) ask('pause', { id: j.id, on: false }, true) }) }
const forget = j => later([j.id], 'اتشال من القايمة. الملفات زي ما هي في مكانها.', () => ask('forget-job', { id: j.id }, true))
const live = j => ['run', 'pause', 'lost', 'ask', 'scan', 'end'].includes(j.state)
const typing = () => window.innerWidth >= 880

// ---- parts

const Sw = ({ on, set, label }) => html`<button class=${'sw' + (on ? ' on' : '')} role="switch" aria-checked=${!!on} aria-label=${label} onClick=${() => set(!on)}></button>`
const Th = ({ x }) => {
  const [bad, setBad] = useState(false)
  const pic = !bad && x.key && (x.kind === 'pic' || x.kind === 'vid' || x.kind === 'app' && S.can.apps)
  return html`<span class="th">${pic ? html`<img src=${thumb(x.key)} onError=${() => setBad(true)} alt=""/>` : html`<${I} n=${x.kind}/>`}</span>`
}
const Sheet = ({ title, full, children, foot, onClose }) => {
  const el = useRef(), bye = onClose || close_
  // Pulled down by its top, it goes away.
  const pull = e => { if (e.target.closest('button') || typing()) return; track(e, { lock: (x, y) => y > Math.abs(x), start: () => { el.current.style.transition = 'none' }, move: (x, y) => { el.current.style.transform = `translateY(${Math.max(0, y)}px)` },
    end: (x, y, v, off) => { const c = el.current; if (!c) return; c.style.transition = ''; if (!off && (y > 130 || v[1] > .7 && y > 30)) { feel(0); c.style.transform = 'translateY(100%)'; setTimeout(bye, lively() ? 170 : 0) } else c.style.transform = '' } }) }
  return html`<div class="veil" onClick=${e => e.target === e.currentTarget && bye()}>
  <section ref=${el} class=${'sheet' + (full ? ' full' : '')} role="dialog" aria-label=${title}><header onPointerDown=${pull}><h2>${title}</h2><button class="icon" aria-label="اقفل" onClick=${bye}><${I} n="x"/></button></header>${children}${foot && html`<div class="foot">${foot}</div>`}</section></div>`
}
/** A card that can be pushed aside. It has to go a good part of the way, so that scrolling never does it. */
const Swipe = ({ n, t, act, peek, children }) => {
  const el = useRef(), [on, setOn] = useState(false)
  const down = e => {
    if (e.target.closest('.txt,input,textarea')) return
    let far = false
    const w = el.current.offsetWidth, need = Math.max(120, w * .42)
    track(e, { lock: (x, y) => Math.abs(x) > Math.abs(y) * 1.4, start: () => { setOn(true); el.current.style.transition = 'none' },
      move: x => { const f = Math.abs(x) > need; if (f !== far) { far = f; feel(0); el.current.parentNode.classList.toggle('far', f) } el.current.parentNode.style.setProperty('--at', x > 0 ? 'left' : 'right'); el.current.style.transform = `translateX(${x}px)` },
      end: (x, y, v, off) => { const c = el.current; if (!c) return; c.style.transition = ''; if (far && !off) { feel(1); c.style.transform = `translateX(${Math.sign(x) * (w + 40)}px)`; setTimeout(() => { act(); if (el.current) { el.current.style.transform = ''; el.current.parentNode.classList.remove('far'); setOn(false) } }, lively() ? 190 : 0) } else { c.style.transform = ''; c.parentNode.classList.remove('far'); setTimeout(() => setOn(false), 220) } } })
  }
  return html`<div class=${'swipe' + (on ? ' on' : '') + (peek && !on ? ' peek' : '')} onPointerDown=${down}><div class="under"><span><${I} n=${n}/>${t}</span><span><${I} n=${n}/>${t}</span></div><div class="over" ref=${el}>${children}</div></div>`
}
const Seg = ({ v, set, of }) => html`<div class="seg" role="tablist">${of.map(([k, l]) => html`<button role="tab" aria-selected=${v === k} class=${v === k ? 'on' : ''} onClick=${() => set(k)}>${l}</button>`)}</div>`
const Qr = ({ t }) => {
  const d = useMemo(() => {
    const q = qrcode(0, 'M'); q.addData(t); q.make()
    const n = q.getModuleCount(); let p = ''
    for (let y = 0; y < n; y++) for (let x = 0; x < n; x++) if (q.isDark(y, x)) { let w = 1; while (x + w < n && q.isDark(y, x + w)) w++; p += `M${x} ${y}h${w}v1h-${w}z`; x += w - 1 }
    return [n, p]
  }, [t])
  return html`<div class="qr" role="img" aria-label="كود للمسح"><svg viewBox=${`0 0 ${d[0]} ${d[0]}`} shape-rendering="crispEdges"><path d=${d[1]} fill="#0e0f11"/></svg></div>`
}
// A place the way people know it: the phone's own storage has no name worth showing.
const placeOf = p => p.replace(/^\/storage\/emulated\/\d+\//, '').replace(/^\/storage\/[0-9A-F]{4}-[0-9A-F]{4}\//i, 'SD/')
const Busy = ({ t }) => html`<div class="busy"><span class="spin"></span>${t}</div>`

// ---- the sky

/** Where the rings of the devices stand. */
function spots(n, w, h, big) {
  const cx = w / 2, cy = h * (n === 1 || n === 3 ? .57 : n ? .5 : .43), rx = Math.min(w / 2 - 56, big ? 260 : 150), top = big ? 92 : 78, low = big ? 98 : 80
  const l = []
  for (let i = 0; i < n; i++) {
    const a = (n === 1 ? -90 : n === 2 ? [-90, 90][i] : -90 + 360 * i / n) * Math.PI / 180, k = n > 8 && i % 2 ? .68 : 1, y = Math.sin(a), ry = Math.min(y < 0 ? cy - top : h - cy - low, n === 1 ? 270 : big ? 230 : 210)
    l.push([cx + Math.cos(a) * rx * k, cy + y * ry * k])
  }
  // On a short screen the owl makes itself smaller rather than sit on a name.
  return { cx, cy, l, k: n ? Math.max(.5, Math.min(1, (Math.min(cy - top, 210) - (big ? 84 : 76)) / (big ? 92 : 71))) : 1 }
}

let stage = null, landed = null
function Sky({ s, multi, setMulti }) {
  const box = useRef(), cv = useRef(), bird = useRef(), st = useRef(), [sz, setSz] = useState([0, 0])
  const jobs = s.jobs.filter(j => ['run', 'pause', 'lost', 'end'].includes(j.state))
  const ids = s.peers.map(p => p.id)
  const peers = [...s.peers, ...jobs.filter(j => !ids.includes(j.peer) && j.peer).map(j => ({ id: j.peer, name: j.pn, type: j.pt, kind: '' })).filter((p, i, a) => a.findIndex(q => q.id === p.id) === i)]
  if (s.web.on && s.web.live && !peers.some(p => p.id === 'web')) peers.push({ id: 'web', name: 'متصفح', type: 'web', kind: '' })
  useEffect(() => { const f = () => box.current && setSz([box.current.clientWidth, box.current.clientHeight]); f(); const o = new ResizeObserver(f); o.observe(box.current); return () => o.disconnect() }, [])
  useEffect(() => { st.current = stage = Stage(box.current, cv.current, bird.current); stage.hold = id => id !== 'web' && open_('dev', { id }); return () => { if (stage === st.current) stage = null; st.current.off() } }, [])
  const big = sz[0] > 560, G = spots(peers.length, sz[0], sz[1], big)
  useEffect(() => { if (sz[0]) st.current.update({ G, peers, jobs, big, asleep: !s.nets.length && s.direct.state !== 'on' && !peers.length }) })
  const total = jobs.filter(j => j.state === 'run').reduce((a, j) => a + j.speed, 0)
  const ready = s.basket.n > 0
  const tap = p => {
    if (st.current.moved) { st.current.moved = false; return }
    if (p.id === 'web') return open_('web')
    const j = jobs.find(j => j.peer === p.id)
    if (multi) return setMulti(multi.includes(p.id) ? multi.filter(x => x !== p.id) : [...multi, p.id])
    feel(0)
    if (ready) return sendTo([p.id])
    if (j) return go('moves')
    open_('dev', { id: p.id })
  }
  const eye = e => st.current && st.current.look(e.clientX, e.clientY, e.pointerType === 'mouse' ? 1600 : 1100)
  return html`<div class="sky" ref=${box} onPointerMove=${eye} onPointerDown=${eye}>
    <canvas ref=${cv}></canvas>
    <div class="where"><${Where} s=${s}/></div>
    <button class="owl" ref=${bird} aria-label="دوّر على الأجهزة تاني" onClick=${() => { st.current.ping(); ask('look', { on: true }, true) }}><${Owl}/></button>
    ${total > 0 ? html`<div class="rate" style=${`left:${G.cx}px;top:${G.cy + (big ? 98 : 75) * G.k + 8}px`}><bdi>${rateOf(total)}</bdi></div>` : landed && html`<div class="rate end" key=${landed.k} style=${`left:${G.cx}px;top:${G.cy + (big ? 98 : 75) * G.k + 8}px`}><${I} n="ok"/>${landed.t}</div>`}
    ${sz[0] > 0 && peers.map(p => {
    const j = jobs.find(j => j.peer === p.id), f = j && j.bytes ? j.done / j.bytes : 0
    return html`<button key=${p.id} data-dev=${p.id} class=${'dev' + (ready && !j && p.id !== 'web' ? ' ready' : '') + (p.waits && !j ? ' waits' : '')} style="left:0;top:0;opacity:0" onClick=${() => tap(p)} aria-label=${p.name} onPointerDown=${e => st.current.grab(p.id, e)}
      onContextMenu=${e => { e.preventDefault(); if (e.button === 2 && p.id !== 'web' && !sheets.length) open_('dev', { id: p.id }) }} onDrop=${e => { e.stopPropagation(); st.current.hover(); dropped(e, p.id) }}>
      <span class="ring"><${I} n=${devIcon(p.type)}/>${j && html`<svg class="arc" viewBox="0 0 76 76" fill="none"><circle cx="38" cy="38" r="35.500" stroke="#33373c" stroke-width="3.500"/><circle cx="38" cy="38" r="35.500" stroke="#f6f7f8" stroke-width="3.500" stroke-linecap="round" pathLength="100" stroke-dasharray=${`${Math.max(.01, f * 100)} 100`}/></svg>`}
      ${multi && multi.includes(p.id) ? html`<span class="tick"><${I} n="ok"/></span>` : p.waits && !j && html`<span class="tick"><${I} n="down"/></span>`}</span>
      <b>${p.name}</b><small>${j ? html`<bdi>${Math.floor(f * 100)}%</bdi>` : p.waits ? 'مستني يستلم' : ROAD[p.kind] || (p.type === 'laptop' ? 'لاب' : p.type === 'web' ? '' : 'موبايل')}</small></button>`
  })}
    ${!peers.length && html`<div class="lone"><p>${ready ? 'على الجهاز التاني افتح OWLSHARE ودوس «استلام»، وهيظهر هنا.' : 'افتح OWLSHARE على الجهازين. اللي هيبعت يدوس «إرسال»، واللي هيستلم يدوس «استلام».'}</p>${!ready && html`<div class="pair"><button class="b s" onClick=${() => open_('meet')}><${I} n="qr"/>وصّل بكود</button><button class="b s" onClick=${() => open_('give')}><${I} n="share"/>ابعت التطبيق</button></div>`}</div>`}
  </div>`
}

function Where({ s }) {
  const k = s.nets.map(n => n.k)
  if (s.busy) return html`<span>${s.busy === 'join' ? 'بدخل على الوصلة المباشرة...' : 'بوصل بالجهاز...'}</span>`
  if (s.direct.state === 'on') return html`<span>الوصلة المباشرة شغالة. <button onClick=${() => open_('meet')}>الكود</button></span>`
  if (!k.length) return html`<span>مفيش شبكة. <button onClick=${() => open_('meet')}>اعمل وصلة مباشرة</button></span>`
  if (s.wifi && s.wifi.band === 2 && k.length === 1) return html`<span>الواي فاي 2.4 جيجا وده بطيء. <button onClick=${() => open_('meet')}>الوصلة المباشرة أسرع</button></span>`
  return html`<span>${[...new Set(k)].map(x => ROAD[x]).join(' و')}</span>`
}

const sendTo = async ids => { const r = await ask('send', { to: ids }); if (r.ok) { setMultiOut(null); shut(); if (typing()) go('moves') } }
let setMultiOut = () => { }

function Tray({ s, multi, setMulti }) {
  const b = s.basket, heap = useRef(), can = s.peers.length > 0, seenThrow = s.set.hintThrow | 0, teach = b.n > 0 && can && seenThrow < 3, wait = s.peers.filter(p => p.waits)
  useEffect(() => { if (!teach) return; const t = setTimeout(() => ask('set', { k: 'hintThrow', v: seenThrow + 1 }, true), 6000); return () => clearTimeout(t) }, [teach])
  if (!b.n) return html`<div class="ways"><button class="b p" onClick=${() => { feel(0); choose() }}><${I} n="up"/>إرسال</button><button class="b take" onClick=${() => { feel(0); open_('take') }}><${I} n="down"/>استلام</button></div>`
  const lift = e => {
    if (!stage || !can) return
    let f
    track(e, { start: () => {
      if (!stage) return false
      const g = heap.current.cloneNode(true); g.className = 'ghost'; document.body.append(g); feel(0); heap.current.classList.add('away')
      f = stage.toss(g, () => { const r = heap.current && heap.current.getBoundingClientRect(); return r && [r.left + r.width / 2, r.top + r.height / 2] }, id => { if (seenThrow < 9) ask('set', { k: 'hintThrow', v: 9 }, true); sendTo([id]) })
    }, move: (x, y, e, v) => f.to(e.clientX, e.clientY - 14, v[0]), end: (x, y, v, off) => { if (heap.current) heap.current.classList.remove('away'); off ? f.let(0, 0) : f.let(v[0], v[1]) } })
  }
  return html`<div class=${'tray' + (can ? ' can' : '')} onPointerDown=${e => !e.target.closest('.icon') && lift(e)}><button class=${'heap' + (teach ? ' teach' : '')} ref=${heap} onClick=${() => open_('basket')} aria-label="اللي اخترته">${b.items.slice(0, 3).map(x => html`<${Th} key=${x.i} x=${x}/>`)}</button>
    <button class="t" onClick=${() => open_('basket')}><b>${thingsOf(b.n)}</b><small><bdi>${sizeOf(b.bytes)}</bdi>${b.counting ? ' وبعدّ الباقي' : b.files > b.n ? html`، <span style="white-space:nowrap">${filesOf(b.files)}</span>` : ''}</small></button>
    <button class="icon" aria-label="زوّد" onClick=${choose}><${I} n="plus"/></button><button class="icon" aria-label="فضّي الاختيار" onClick=${() => ask('empty')}><${I} n="x"/></button></div>
    ${multi ? html`<div class="pair"><button class="b" onClick=${() => setMulti(null)}>رجوع</button><button class="b p" style="flex:1" disabled=${!multi.length} onClick=${() => sendTo(multi)}>${multi.length > 1 ? `ابعت لـ ${many(multi.length, '', 'جهازين', 'أجهزة', 'جهاز')}` : 'ابعت'}</button></div>`
      : can ? html`<div class="sub" style="text-align:center">${wait.length === 1 ? html`<bdi>${wait[0].name}</bdi> مستني يستلم. ارميها عليه، أو دوس عليه` : 'ارميها على الجهاز، أو دوس عليه'}${s.peers.length > 1 ? html`، أو <button style="text-decoration:underline;text-underline-offset:4px;color:var(--silver)" onClick=${() => setMulti([])}>اختار كذا جهاز</button>` : ''}</div>`
        : html`<div class="pair"><button class="b s" onClick=${() => open_('meet', { v: s.me.type === 'phone' ? 'scan' : 'mine' })}><${I} n="qr"/>${s.me.type === 'phone' ? 'امسح كود المستلم' : 'وصّل بكود'}</button><button class="b s" onClick=${() => open_('web', { go: 1 })}><${I} n="web"/>من المتصفح</button></div>`}`
}

const choose = () => S.can.native ? open_('choose') : open_('pick')

// ---- transfers

function Job({ j, s }) {
  const f = j.bytes ? Math.min(1, j.done / j.bytes) : 0, on = live(j), eta = j.speed > 0 ? (j.bytes - j.done) / j.speed : 0
  const name = j.text != null ? 'كلام' : j.title, more = j.text == null && topCount(j) - 1
  const st = { scan: j.out ? 'بجهّز القايمة' : 'بستلم القايمة', ask: j.out ? 'مستني موافقة الطرف التاني' : 'مستنيك', pause: 'واقف مؤقتًا', lost: 'الاتصال اتقطع. بحاول أرجّعه وهكمّل من نفس المكان', end: 'بخلّص اللمسات الأخيرة', done: j.out ? 'اتبعت' : 'وصل', fail: WHY[j.why] || WHY.error, held: j.why === 'space' ? 'المساحة خلصت' : WHY[j.why] || '', stop: WHY[j.why] || 'وقف', no: WHY.user }[j.state]
  const pl = j.places || []
  const took = j.ended && j.began ? (j.ended - j.began) / 1000 : 0
  const fresh = j.state === 'done' && Date.now() - j.ended < 4000
  return html`<article class=${'card job' + (fresh ? ' fresh' : '')}><div class="top"><span class="th"><${I} n=${fresh ? 'ok' : j.text != null ? 'txt' : j.files === 1 && !j.dirs ? 'file' : 'dir'}/></span>
    <div class="t"><h3 class="name"><bdi>${nm(name || '…')}</bdi>${more > 0 && html`<span>و${thingsOf(more)} معاه</span>`}</h3><div class="sub">${j.out ? 'لـ' : 'من'} <bdi>${j.pn || (j.peer === 'web' ? 'متصفح' : 'جهاز')}</bdi>${!on && j.ended ? '، ' + whenOf(j.ended) : ''}</div></div>
    ${!on && j.state !== 'held' && html`<button class="icon" aria-label="شيله من القايمة" onClick=${() => forget(j)}><${I} n="x"/></button>`}</div>
    ${on && j.text == null && html`<div class=${'bar' + (['scan', 'ask', 'end', 'lost'].includes(j.state) ? ' wait' : '')}><i style=${['scan', 'ask', 'end', 'lost'].includes(j.state) ? '' : `width:${f * 100}%`}></i></div>`}
    ${j.state === 'run' ? html`<div class="facts"><span class="v"><bdi>${rateOf(j.speed)}</bdi></span><span><bdi>${sizeOf(j.done)}</bdi> من <bdi>${sizeOf(j.bytes)}</bdi></span>${eta > 0 && html`<span>باقي ${timeOf(eta)}</span>`}</div>`
      : html`<div class="facts" style=${on ? '' : 'margin-top:12px'}><span>${st}</span>${j.state === 'ask' && j.out && !j.ver && j.sas && html`<span>الرقم اللي لازم يظهر عنده: <b class="ltr" style="color:var(--white);font-size:17px;letter-spacing:.1em">${j.sas}</b></span>`}
        ${j.state === 'done' && j.text == null && html`<span><bdi>${sizeOf(j.bytes || j.done)}</bdi>${j.files > 1 ? '، ' + filesOf(j.files) : ''}</span>${took > 1 && j.bytes > 5e6 && html`<span>بسرعة <bdi>${rateOf(j.bytes / took)}</bdi></span>`}`}
        ${j.state === 'held' && j.need > 0 && html`<span>فضّي <bdi>${sizeOf(j.need)}</bdi> وكمّل</span>`}</div>`}
    ${j.ways && j.state === 'run' && html`<div class="facts" style="margin-top:9px">${Object.keys(j.ways).map(k => html`<span class="chip"><${I} n=${{ wifi: 'wifi', direct: 'bolt', usb: 'usb', wire: 'wire' }[k]}/>${ROAD[k]}${Object.keys(j.ways).length > 1 ? html` <bdi>${rateOf(j.ways[k])}</bdi>` : ''}</span>`)}<span class="chip"><${I} n="lock"/>متشفّر</span></div>`}
    ${j.text != null && !(!j.out && j.state === 'ask') && html`<div class="txt">${j.text}</div>`}
    ${j.nfail > 0 && html`<details style="margin-top:10px"><summary class="sub" style="cursor:pointer">${filesOf(j.nfail)} متبعتش</summary><div class="txt" style="font-size:13px">${j.failed.map(x => x.p).join('\n')}</div></details>`}
    <${Acts} j=${j} s=${s} pl=${pl}/></article>`
}
const topCount = j => j.roots > 0 ? j.roots : j.top ? j.top.length : j.places ? j.places.length : 1

function Acts({ j, s, pl }) {
  const b = (n, l, f, p) => html`<button class=${'b s' + (p ? ' p' : '')} onClick=${f}><${I} n=${n}/>${l}</button>`
  const a = []
  if (j.state === 'run') a.push(b('pause', 'وقفة', () => ask('pause', { id: j.id, on: true })))
  if (j.state === 'pause') a.push(b('play', 'كمّل', () => ask('pause', { id: j.id, on: false }), 1))
  if (j.state === 'held' && !j.out) a.push(b('play', 'كمّل', async () => { const r = await ask('again', { id: j.id }); if (r.ok && j.why === 'restart') say('لو مكمّلش، ابعت نفس الحاجة تاني من الجهاز التاني وهيكمّل من مكانه.') }, 1))
  if ((['fail', 'stop', 'no'].includes(j.state) || j.state === 'held') && j.out) a.push(b('again', j.done > 0 ? 'كمّل' : 'ابعت تاني', () => ask('again', { id: j.id }), 1))
  if (live(j) && j.state !== 'end' || j.state === 'held') a.push(b('stop', 'وقّف', () => ask('stop', { id: j.id })))
  if (j.state === 'done' && j.text != null) a.push(b('copy', 'انسخ', () => copy(j.text), 1), /^https?:\/\/\S+$/.test(j.text.trim()) && b('web', 'افتح اللينك', () => ask('link', { url: j.text.trim() })))
  if ((j.state === 'done' || j.state === 'stop') && pl.length) {
    const one = pl.length === 1, apk = pl.find(p => /\.apks?$/i.test(p))
    if (one && apk && s.can.install) a.push(b('down', 'ثبّت', () => ask('install', { path: apk }), 1))
    else if (one) a.push(b('eye', 'افتح', () => ask('open', { path: pl[0] }), 1))
    if (s.can.reveal) a.push(b('dir', 'المكان', () => ask('reveal', { path: pl[0] })))
    else if (!one) a.push(b('dir', 'المكان', () => ask('open', { path: pl[0].replace(/\/[^/]*$/, '') })))
    if (s.can.shareOut) a.push(b('share', 'شير', () => ask('share-out', { paths: pl.slice(0, 100) })))
  }
  return a.length ? html`<div class="acts">${a}</div>` : null
}
const copy = async t => { if (S.can.copy) await ask('copy', { text: t }); else try { await navigator.clipboard.writeText(t) } catch (e) { return say(WHY.error) } say('اتنسخ') }

function Moves({ s }) {
  const on = s.jobs.filter(j => live(j) && !(j.state === 'ask' && !j.out) && !(j.state === 'scan' && !j.out) || j.state === 'held').filter(j => !gone.has(j.id)), off = [...s.jobs.filter(j => !live(j) && j.state !== 'held'), ...s.past].filter(j => !gone.has(j.id)).sort((a, b) => b.ended - a.ended)
  const taught = s.set.hintSwipe | 0, teach = taught < 2 && on.length + off.length > 0
  useEffect(() => { if (!teach) return; const t = setTimeout(() => ask('set', { k: 'hintSwipe', v: taught + 1 }, true), 7000); return () => clearTimeout(t) }, [teach])
  if (!on.length && !off.length) return html`<div class="page"><div class="none"><${I} n="move"/><p>كل حاجة تبعتها أو تستلمها هتلاقيها هنا، ومعاها سرعتها ومكانها.</p></div></div>`
  const all = () => { const l = off.map(j => j.id); later(l, 'القايمة اتمسحت. الملفات زي ما هي في مكانها.', async () => { const n = S.jobs.filter(j => !live(j) && j.state !== 'held' && !l.includes(j.id)).length; if (!n) await ask('forget-past', {}, true); else for (const id of l) await ask('forget-job', { id }, true) }) }
  const card = (j, i) => j.state === 'end' ? html`<${Job} key=${j.id} j=${j} s=${s}/>` : html`<${Swipe} key=${j.id} peek=${teach && !i} n=${live(j) || j.state === 'held' ? 'stop' : 'x'} t=${live(j) || j.state === 'held' ? 'وقّف' : 'شيله من القايمة'} act=${() => { if (taught < 9) ask('set', { k: 'hintSwipe', v: 9 }, true); live(j) || j.state === 'held' ? stopIt(j) : forget(j) }}><${Job} j=${j} s=${s}/></${Swipe}>`
  return html`<div class="page">${teach && html`<div class="sub hint">اسحب الكارت لأي ناحية عشان توقف النقل أو تشيله من القايمة.</div>`}${on.map(card)}
    ${off.length > 0 && html`<div class="lab"><span>اللي فات</span><button class="b q s" onClick=${all}>امسح القايمة</button></div>`}${off.slice(0, 80).map((j, i) => card(j, i + on.length))}</div>`
}

// ---- someone wants to send

function Offer({ j, s }) {
  const [always, setAlways] = useState(false)
  const top = j.top || [], more = (j.files || 0) + (j.dirs || 0)
  return html`<div class="veil"><section class="sheet" role="alertdialog" aria-label="طلب استلام"><div class="body" style="padding-top:22px">
    <div class="job top g14" style="display:flex;gap:14px;align-items:center"><span class="th" style="width:56px;height:56px;border-radius:50%"><${I} n=${devIcon(j.pt)}/></span><div style="min-width:0"><h2><bdi>${j.pn}</bdi></h2><div class="sub">${j.text != null ? 'باعتلك كلام' : `عايز يبعتلك ${filesOf(j.files)}، `}${j.text == null && html`<bdi>${sizeOf(j.bytes)}</bdi>`}</div></div></div>
    ${j.text == null && html`<div class="card list">${top.slice(0, 4).map(x => html`<div class="row" style="min-height:46px"><${I} n=${x.s < 0 ? 'dir' : 'file'}/><div class="t"><b><bdi>${nm(x.n)}</bdi></b></div><small>${x.s < 0 ? 'فولدر' : html`<bdi>${sizeOf(x.s)}</bdi>`}</small></div>`)}${top.length > 4 && html`<div class="row" style="min-height:42px"><small>و${top.length >= 50 ? 'حاجات تانية' : thingsOf(top.length - 4) + ' كمان'}</small></div>`}</div>`}
    ${j.ver ? html`<div class="note"><${I} n="shield"/><span>الجهاز ده معروف ومتأكدين منه.</span></div>` : html`<div class="card" style="text-align:center"><div class="sub">الرقم ده لازم يكون هو نفسه على جهازه</div><div class="big">${j.sas}</div></div>`}
    ${j.problem === 'space' && html`<div class="note"><${I} n="info"/><span>المساحة مش كفاية. فضّي <bdi>${sizeOf(j.need)}</bdi> أو غيّر مكان الحفظ من الإعدادات.</span></div>`}
    ${j.problem === 'fat' && html`<div class="note"><${I} n="info"/><span>${WHY.fat}</span></div>`}
    <button class="row" style="min-height:40px;padding:0" onClick=${() => setAlways(!always)}><span class=${'mark' + (always ? ' on' : '')}><${I} n="ok"/></span><span>استلم من الجهاز ده دايمًا من غير ما تسألني</span></button>
    <div class="pair" style="flex-wrap:nowrap"><button class="b" style="flex:1" onClick=${() => ask('no', { id: j.id })}>ارفض</button><button class="b p" style="flex:2" disabled=${!j.listed || !!j.problem} onClick=${async () => { if (s.perm.save === 'no') { const r = await ask('perm', { k: 'files' }); if (!r.v) return say('محتاج إذن التخزين عشان أحفظ اللي هيوصل.') } ask('yes', { id: j.id, always }); if (j.text != null) go('moves') }}>${j.listed ? 'استلم' : 'لحظة...'}</button></div>
  </div></section></div>`
}

// ---- choosing

const KINDS = [['pic', 'صور'], ['vid', 'فيديو'], ['files', 'ملفات وفولدرات'], ['snd', 'صوت'], ['app', 'تطبيقات'], ['txt', 'كلام']]

function Pick({ s, p }) {
  const [k, setK] = useState(p.k || 'pic')
  const have = new Set(s.basket.items.map(x => x.key))
  const flip = x => have.has(x.key) ? ask('drop-key', { key: x.key }) : ask('add', { keys: [x.key] })
  const n = s.basket.n
  return html`<${Sheet} title="اختار اللي هتبعته" full foot=${html`<button class="b p w" onClick=${close_}>${n ? `تمام، ${thingsOf(n)}` : 'رجوع'}${n > 0 && html`<span style="font-weight:400"><bdi>${sizeOf(s.basket.bytes)}</bdi></span>`}</button>`}>
    <div class="tabs">${KINDS.filter(x => x[0] !== 'app' || s.can.apps).map(([a, l]) => html`<button class=${k === a ? 'on' : ''} onClick=${() => setK(a)}>${l}</button>`)}</div>
    <div class="body" style="flex:1;padding-top:0">${k === 'txt' ? html`<${TextTo} s=${s} p=${p}/>` : k !== 'app' && s.perm.files !== 'yes' ? html`<${NeedFiles} s=${s} k=${k}/>` : k === 'files' ? html`<${Browse} s=${s} have=${have} flip=${flip}/>` : html`<${Gallery} key=${k} k=${k} have=${have} flip=${flip}/>`}</div></${Sheet}>`
}

const NeedFiles = ({ k }) => html`<div class="none" style="color:var(--silver);max-width:360px"><${I} n="dir"/><h3 style="margin-bottom:6px;font-weight:600">اسمح بالوصول للملفات مرة واحدة</h3><p class="sub">عشان تختار أي ملف أو فولدر على الموبايل وتبعته زي ما هو.</p>
  <div style="display:grid;gap:10px;margin-top:20px"><button class="b p" onClick=${() => ask('perm', { k: 'files' })}>اسمح</button><button class="b" onClick=${() => ask('system-pick', { k })}>اختار من غير إذن</button>${k === 'files' && html`<button class="b" onClick=${() => ask('system-pick', { k: 'tree' })}>اختار فولدر</button>`}</div></div>`

function Gallery({ k, have, flip }) {
  const [l, setL] = useState(null), [end, setEnd] = useState(false), busy = useRef(false), foot = useRef(), at = useRef(0)
  const more = async () => {
    if (busy.current || end) return
    busy.current = true
    const r = await ask('gallery', { k, from: at.current, n: 90 }, true)
    busy.current = false
    const v = r.ok && r.v ? r.v : []
    at.current += v.length
    if (v.length < 90) setEnd(true)
    setL(o => [...(o || []), ...v])
  }
  useEffect(() => { more() }, [])
  useEffect(() => { if (!foot.current) return; const o = new IntersectionObserver(e => e[0].isIntersecting && more(), { rootMargin: '600px' }); o.observe(foot.current); return () => o.disconnect() })
  if (!l) return html`<${Busy} t="بجيبهم..."/>`
  if (!l.length) return html`<div class="none"><${I} n=${k}/><p>مفيش حاجة هنا.</p></div>`
  const all = l.length > 1 && l.every(x => have.has(x.key))
  return html`<div class="lab" style="padding-top:0"><span>${end ? thingsOf(l.length) : 'الأحدث الأول'}</span>${k !== 'app' && html`<button class="b q s" onClick=${async () => { if (all) for (const x of l) await ask('drop-key', { key: x.key }, true); else ask('add', { keys: l.map(x => x.key) }) }}>${all ? 'الغي الكل' : 'اختار اللي ظاهر'}</button>`}</div>
    ${k === 'pic' || k === 'vid' ? html`<div class="grid">${l.map(x => html`<button key=${x.key} class=${'cell' + (have.has(x.key) ? ' on' : '')} onClick=${() => flip(x)} aria-label=${x.name}><${I} n=${k}/><span class="nm"><bdi>${nm(x.name)}</bdi></span><img loading="lazy" src=${thumb(x.key)} alt="" onLoad=${e => { e.target.style.opacity = 1 }}/>${x.dur > 0 && html`<span class="d"><bdi>${Math.floor(x.dur / 60000)}:${String(Math.floor(x.dur / 1000) % 60).padStart(2, '0')}</bdi></span>`}<span class="mark"><${I} n="ok"/></span></button>`)}</div>`
      : html`<div class="card list">${l.map(x => html`<button key=${x.key} class=${'row' + (have.has(x.key) ? ' on' : '')} onClick=${() => flip(x)}><${Th} x=${{ ...x, kind: k }}/><div class="t"><b><bdi>${nm(x.name)}</bdi></b><small><bdi>${sizeOf(x.size)}</bdi></small></div><span class="mark"><${I} n="ok"/></span></button>`)}</div>`}
    <div ref=${foot} style="height:1px"></div>`
}

function Browse({ s, have, flip }) {
  const [at, setAt] = useState(null), [l, setL] = useState(null), [n, setN] = useState(200)
  const root = s.roots.find(r => at && (at === r.p || at.startsWith(r.p + '/')))
  useEffect(() => { if (!at) return setL(null); let on = true; setL(null); setN(200); ask('ls', { path: at }).then(r => { if (on) r.ok ? setL(r.v.items) : setAt(null) }); return () => { on = false } }, [at])
  if (!at) return html`<div class="card list">${s.roots.map(r => html`<button class="row" onClick=${() => setAt(r.p)}><${I} n=${r.k || 'dir'}/><div class="t"><b>${r.n}</b>${r.free > 0 && html`<small>فاضي <bdi>${sizeOf(r.free)}</bdi></small>`}</div><${I} n="next"/></button>`)}</div>`
  const parts = at.slice(root ? root.p.length : 0).split('/').filter(Boolean)
  return html`<div class="crumbs"><button onClick=${() => setAt(null)}>الأماكن</button>${root && html`<button onClick=${() => setAt(root.p)}>${root.n}</button>`}${parts.map((x, i) => html`<button onClick=${() => setAt(root.p + '/' + parts.slice(0, i + 1).join('/'))}><bdi>${x}</bdi></button>`)}</div>
    ${!l ? html`<${Busy} t="بفتح الفولدر..."/>` : !l.length ? html`<div class="none"><${I} n="dir"/><p>الفولدر ده فاضي.</p></div>` : html`<div class="card list">${l.slice(0, n).map(x => {
    const key = 'f:' + x.p, on = have.has(key)
    return html`<div key=${x.p} class=${'row' + (on ? ' on' : '')}><button class="g13" style="display:flex;gap:13px;align-items:center;flex:1;min-width:0" onClick=${() => x.d ? setAt(x.p) : flip({ key })}><${Th} x=${{ ...x, key, kind: x.k }}/><div class="t"><b><bdi>${nm(x.n)}</bdi></b><small>${x.d ? 'فولدر' : html`<bdi>${sizeOf(x.s)}</bdi>`}</small></div></button><button class=${'mark' + (on ? ' on' : '')} style="width:30px;height:30px" aria-label=${'اختار ' + x.n} onClick=${() => flip({ key })}><${I} n="ok"/></button></div>`
  })}</div>${l.length > n && html`<button class="b" onClick=${() => setN(n + 400)}>اعرض أكتر</button>`}`}`
}

const Choose = ({ s, p }) => html`<${Sheet} title="اختار اللي هتبعته"><div class="body"><div class="card list">
  <button class="row" onClick=${async () => { close_(); after(await ask('native-pick', { k: 'files' }), p) }}><${I} n="file"/><div class="t"><b>ملفات</b><small>أي نوع وأي حجم</small></div><${I} n="next"/></button>
  <button class="row" onClick=${async () => { close_(); after(await ask('native-pick', { k: 'dirs' }), p) }}><${I} n="dir"/><div class="t"><b>فولدرات</b><small>بتتبعت زي ما هي من غير ضغط</small></div><${I} n="next"/></button>
  <button class="row" onClick=${() => { close_(); open_('text', p) }}><${I} n="txt"/><div class="t"><b>كلام أو لينك</b><small>اكتبه أو الصقه</small></div><${I} n="next"/></button></div>
  <div class="note"><${I} n="info"/><span>تقدر كمان تسحب الملفات والفولدرات وترميها على الجهاز اللي عايزه.</span></div></div></${Sheet}>`
const after = (r, p) => { if (r.ok && r.v > 0 && p && p.to) sendTo([p.to]) }

function TextTo({ s, p }) {
  const [t, setT] = useState(p && p.t || ''), box = useRef()
  useEffect(() => { if (box.current && typing()) box.current.focus() }, [])
  const send = async id => { const r = await ask('text', { text: t, to: [id] }); if (r.ok) { shut(); go('moves') } }
  const to = p && p.to && s.peers.find(x => x.id === p.to)
  return html`<textarea class="in" ref=${box} value=${t} onInput=${e => setT(e.target.value)} placeholder="اكتب أو الصق هنا"></textarea>
    ${s.can.paste && !t && html`<button class="b" onClick=${async () => { const r = await ask('paste'); if (r.ok && r.v) setT(r.v) }}><${I} n="copy"/>الصق اللي نسخته</button>`}
    ${to ? html`<button class="b p" disabled=${!t.trim()} onClick=${() => send(to.id)}><${I} n="send"/>ابعت لـ <bdi>${to.name}</bdi></button>`
      : s.peers.length ? html`<div class="card list">${s.peers.map(x => html`<button class="row" disabled=${!t.trim()} onClick=${() => t.trim() ? send(x.id) : say('اكتب حاجة الأول.')}><${I} n=${devIcon(x.type)}/><div class="t"><b><bdi>${nm(x.name)}</bdi></b></div><${I} n="send"/></button>`)}</div>` : html`<div class="sub">لما يظهر جهاز قريب هتقدر تبعتله من هنا.</div>`}`
}

const Basket = ({ s }) => { useEffect(() => { if (!s.basket.n) close_() }); return html`<${Sheet} title=${thingsOf(s.basket.n)}><div class="body"><div class="card list">${s.basket.items.map(x => html`<div class="row" key=${x.i}><${Th} x=${x}/><div class="t"><b><bdi>${nm(x.name)}</bdi></b><small><bdi>${sizeOf(x.size)}</bdi>${x.dir ? '، ' + filesOf(x.files) : ''}</small></div><button class="icon" aria-label=${'شيل ' + x.name} onClick=${() => ask('take-out', { i: x.i })}><${I} n="x"/></button></div>`)}</div>
  ${s.basket.n > s.basket.items.length && html`<div class="sub">و${thingsOf(s.basket.n - s.basket.items.length)} كمان</div>`}<div class="pair"><button class="b" onClick=${() => ask('empty')}><${I} n="bin"/>فضّي الكل</button><button class="b" onClick=${() => { close_(); choose() }}><${I} n="plus"/>زوّد</button></div></div></${Sheet}>` }

function Dev({ s, p }) {
  const d = s.peers.find(x => x.id === p.id)
  useEffect(() => { if (!d) close_() })
  if (!d) return null
  return html`<${Sheet} title=${d.name}><div class="body"><div class="card list">
    <button class="row" onClick=${() => { close_(); s.basket.n ? sendTo([d.id]) : s.can.native ? open_('choose', { to: d.id }) : open_('pick', { to: d.id }) }}><${I} n="file"/><div class="t"><b>${s.basket.n ? `ابعت ${thingsOf(s.basket.n)}` : 'ابعت ملفات أو فولدرات'}</b></div><${I} n="next"/></button>
    <button class="row" onClick=${() => { close_(); open_('text', { to: d.id }) }}><${I} n="txt"/><div class="t"><b>ابعت كلام أو لينك</b></div><${I} n="next"/></button>
    <div class="row"><${I} n="shield"/><div class="t"><b>جهاز موثوق</b><small>يستلم ويبعت من غير ما يسألك كل مرة</small></div><${Sw} on=${d.trusted} label="جهاز موثوق" set=${v => ask('trust', { id: d.id, on: v })}/></div></div>
    ${d.kind && html`<div class="note"><${I} n=${{ wifi: 'wifi', direct: 'bolt', usb: 'usb', wire: 'wire' }[d.kind]}/><span>أسرع طريق ليه دلوقتي: ${ROAD[d.kind]}</span></div>`}</div></${Sheet}>`
}

// ---- meeting by code

function Meet({ s, p }) {
  const [v, setV] = useState(p.v || 'mine')
  return html`<${Sheet} title="وصّل جهازين ببعض"><div class="body"><${Seg} v=${v} set=${setV} of=${[['mine', 'الكود بتاعي'], ['scan', 'امسح كود'], ['type', 'اكتب كود']]}/>
    ${v === 'mine' ? html`<${Mine} s=${s}/>` : v === 'scan' ? html`<${Scan} s=${s} got=${met}/>` : html`<${Type} s=${s}/>`}</div></${Sheet}>`
}
const met = async t => {
  const r = await ask('scan', { text: t })
  if (r.ok) { shut(); go('home'); if (S.basket.n) sendTo([r.v]); else say('اتوصلتوا. اختار اللي هتبعته.') }
  return r.ok
}
const split = c => c ? `${c.slice(0, 4)} ${c.slice(4, 7)} ${c.slice(7)}` : ''

function Mine({ s }) {
  const [c, setC] = useState(null), d = s.direct
  useEffect(() => { ask('card').then(r => r.ok && setC(r.v)) }, [d.state, s.nets.map(n => n.a).join()])
  const on = d.state === 'on', any = s.nets.length > 0
  return html`${(on || any) && c ? html`<${Qr} t=${c.qr}/><p class="sub" style="text-align:center">امسحه من OWLSHARE على الجهاز التاني.</p>` : d.state === 'start' ? '' : html`<div class="none" style="padding:18px"><${I} n="wifi"/><p>مفيش شبكة دلوقتي. شغّل الوصلة المباشرة والجهازين هيتوصلوا من غير راوتر ولا نت.</p></div>`}
    ${on && d.code && html`<div class="card" style="text-align:center"><div class="sub">لو الجهاز التاني من غير كاميرا، اكتب عليه الكود ده</div><div class="code">${split(d.code)}</div></div>`}
    ${on && !d.code && d.ssid && html`<div class="card" style="text-align:center"><div class="sub">لو الجهاز التاني من غير كاميرا، ادخل من عليه على الشبكة دي</div><div class="code" style="font-size:19px;letter-spacing:.02em">${d.ssid}</div><div class="code" style="font-size:19px;letter-spacing:.04em">${d.pass}</div></div>`}
    ${s.can.direct && html`<div class="card list"><div class="row"><${I} n="bolt"/><div class="t"><b>وصلة مباشرة</b><small>${d.state === 'start' ? 'بشغّلها...' : d.state === 'fail' ? WHY[d.why] || WHY.no : s.me.type === 'laptop' ? 'اللاب يعمل شبكة للجهاز التاني من غير راوتر' : 'جهاز لجهاز من غير راوتر، وده أسرع'}</small></div>${d.state === 'start' ? html`<span class="spin"></span>` : html`<${Sw} on=${on} label="وصلة مباشرة" set=${async v => { if (v && s.perm.near === 'no') { const r = await ask('perm', { k: 'near' }); if (!r.ok || !r.v) return say(WHY.perm) } ask('direct', { on: v }) }}/>`}</div>
      <button class="row" onClick=${() => open_('usb')}><${I} n="usb"/><div class="t"><b>كابل USB</b><small>بين موبايل ولاب، من غير واي فاي</small></div><${I} n="next"/></button></div>`}
    ${!s.can.direct && html`<div class="card list"><button class="row" onClick=${() => open_('usb')}><${I} n="usb"/><div class="t"><b>كابل USB</b><small>بين موبايل ولاب، من غير واي فاي</small></div><${I} n="next"/></button></div>`}`
}

function Scan({ s, got }) {
  const v = useRef(), [why, setWhy] = useState(''), [busy, setBusy] = useState(false), lock = useRef(false)
  useEffect(() => {
    let st, on = true, t
    const cv = document.createElement('canvas'), g = cv.getContext('2d', { willReadFrequently: true })
    ;(async () => {
      if (s.can.camera === 'ask') { const r = await ask('perm', { k: 'cam' }, true); if (!r.ok || !r.v) return on && setWhy('no') }
      try { st = await navigator.mediaDevices.getUserMedia({ video: { facingMode: 'environment', width: { ideal: 1280 } } }) } catch (e) { return on && setWhy(e.name === 'NotFoundError' ? 'none' : 'no') }
      if (!on) return st.getTracks().forEach(x => x.stop())
      v.current.srcObject = st; v.current.play().catch(() => { })
      const look = async () => {
        if (!on) return
        const e = v.current
        if (e && e.videoWidth && !lock.current) {
          const m = Math.min(e.videoWidth, e.videoHeight), k = Math.min(720, m)
          cv.width = cv.height = k; g.drawImage(e, (e.videoWidth - m) / 2, (e.videoHeight - m) / 2, m, m, 0, 0, k, k)
          const r = jsQR(g.getImageData(0, 0, k, k).data, k, k, { inversionAttempts: 'dontInvert' })
          if (r && r.data) { lock.current = true; setBusy(true); if (navigator.vibrate) navigator.vibrate(30); const ok = await got(r.data); if (!on) return; setBusy(false); setTimeout(() => { lock.current = false }, ok ? 9e9 : 2500) }
        }
        t = setTimeout(look, 130)
      }
      look()
    })()
    return () => { on = false; clearTimeout(t); st && st.getTracks().forEach(x => x.stop()) }
  }, [])
  if (why) return html`<div class="none"><${I} n="cam"/><p>${why === 'none' ? 'مفيش كاميرا على الجهاز ده. اكتب الكود بدل ما تمسحه.' : 'الكاميرا مقفولة على OWLSHARE. اسمح بيها من إعدادات الجهاز، أو اكتب الكود.'}</p></div>`
  return html`<div class="cam"><video ref=${v} muted playsinline></video></div>${busy ? html`<${Busy} t=${s.busy === 'join' ? 'بدخل على الوصلة المباشرة...' : 'بوصل بالجهاز...'}/>` : html`<p class="sub" style="text-align:center">وجّه الكاميرا على الكود اللي على شاشة الجهاز التاني.</p>`}`
}

function Type({ s }) {
  const [c, setC] = useState(''), [busy, setBusy] = useState(false)
  const ip = /\./.test(c), code = c.toUpperCase().replace(/[^A-Z0-9]/g, '')
  const run = async () => { setBusy(true); const r = await ask(ip ? 'dial' : 'join', ip ? { at: c } : { code }); setBusy(false); if (r.ok) { shut(); go('home'); if (S.basket.n) sendTo([r.v]); else say('اتوصلتوا. اختار اللي هتبعته.') } }
  return html`<p class="sub">اكتب كود الوصلة المباشرة اللي ظاهر على الجهاز التاني، أو عنوانه لو إنتوا على نفس الشبكة.</p>
    <input class="in ltr" style="text-align:center;font-size:20px;letter-spacing:.06em" value=${c} onInput=${e => setC(e.target.value)} placeholder="K7M2 9XQ P4T" autocapitalize="characters" autocomplete="off" spellcheck="false" onKeyDown=${e => e.key === 'Enter' && run()}/>
    ${busy ? html`<${Busy} t=${s.busy === 'join' ? 'بدخل على الوصلة المباشرة...' : 'بوصل بالجهاز...'}/>` : html`<button class="b p" disabled=${ip ? c.length < 7 : code.length !== 10} onClick=${run}>وصّل</button>`}
    ${s.me.type === 'laptop' && !ip && html`<div class="note"><${I} n="info"/><span>اللاب هيسيب الواي فاي الحالي ويدخل على وصلة الموبايل، وبعد ما تخلص يرجع لشبكته.</span></div>`}
    ${s.nets.length > 0 && html`<div class="note"><${I} n="wifi"/><span>عنوان الجهاز ده: ${s.nets.map((n, i) => html`${i ? '، ' : ''}<bdi class="ltr">${n.a}</bdi>`)}</span></div>`}`
}

// ---- waiting to receive

function Take({ s }) {
  const [c, setC] = useState(null), d = s.direct, on = d.state === 'on', any = on || s.nets.length > 0
  const [t0] = useState(() => new Set(s.jobs.map(j => j.id)))
  useEffect(() => {
    ask('wait', { on: true }, true); const stay = x => window.Owl && window.Owl.stay && window.Owl.stay(x); stay(true)
    return () => { raw('wait', { on: false }); stay(false) }
  }, [])
  useEffect(() => { ask('card').then(r => r.ok && setC(r.v)) }, [d.state, s.nets.map(n => n.a).join()])
  // Something is on its way here: the picture of it is on the home screen.
  const come = s.jobs.some(j => !j.out && !t0.has(j.id) && ['run', 'end', 'done'].includes(j.state))
  useEffect(() => { if (come) { shut(); go(typing() ? 'moves' : 'home') } }, [come])
  const near = async v => { if (v && s.perm.near === 'no') { const r = await ask('perm', { k: 'near' }); if (!r.ok || !r.v) return say(WHY.perm) } ask('direct', { on: v }) }
  return html`<${Sheet} title="استلام"><div class="body take">
    <button class="who" onClick=${() => open_('name')}><span class="ring"><${I} n=${devIcon(s.me.type)}/></span><b><bdi>${s.me.name}</bdi></b><small>${any ? 'جاهز يستلم' : d.state === 'start' ? 'بشغّل الوصلة المباشرة...' : 'مفيش شبكة'}</small></button>
    ${any && c ? html`<${Qr} t=${c.qr}/><p class="sub" style="text-align:center">${s.set.hidden ? 'الجهاز ده مخفي. على الجهاز اللي هيبعت امسح الكود من OWLSHARE.' : 'على الجهاز اللي هيبعت اختار اسم الجهاز ده، أو امسح الكود من OWLSHARE.'}</p>
      ${on && d.code ? html`<div class="card" style="text-align:center"><div class="sub">من غير كاميرا؟ على الجهاز التاني افتح «اكتب كود» واكتب ده</div><div class="code">${split(d.code)}</div></div>`
        : !on && s.nets[0] && html`<div class="sub" style="text-align:center">من غير كاميرا؟ على الجهاز التاني افتح «اكتب كود» واكتب <bdi class="ltr" style="color:var(--silver);font-weight:600;user-select:text;-webkit-user-select:text">${s.nets[0].a}</bdi></div>`}`
      : d.state === 'start' ? html`<${Busy} t="بشغّل الوصلة المباشرة..."/>` : s.can.direct ? html`<button class="b p" onClick=${() => near(true)}><${I} n="bolt"/>شغّل الوصلة المباشرة</button><p class="sub" style="text-align:center">${d.state === 'fail' ? WHY[d.why] || WHY.no : 'الجهازين هيتوصلوا ببعض من غير راوتر ولا نت.'}</p>` : html`<p class="sub" style="text-align:center">ادخل على واي فاي أو وصّل كابل.</p>`}
    ${any && html`<div class="card list">${s.can.direct && html`<div class="row"><${I} n="bolt"/><div class="t"><b>وصلة مباشرة</b><small>${d.state === 'start' ? 'بشغّلها...' : d.state === 'fail' ? WHY[d.why] || WHY.no : 'جهاز لجهاز من غير راوتر'}</small></div>${d.state === 'start' ? html`<span class="spin"></span>` : html`<${Sw} on=${on} label="وصلة مباشرة" set=${near}/>`}</div>`}
      <button class="row" onClick=${() => open_('web', { go: 1 })}><${I} n="web"/><div class="t"><b>من آيفون أو جهاز من غير التطبيق</b><small>يفتح صفحة ويبعتلك منها</small></div><${I} n="next"/></button></div>`}
  </div></${Sheet}>`
}

const Usb = ({ s }) => html`<${Sheet} title="كابل USB بين موبايل ولاب"><div class="body">
  ${[['وصّل الموبايل باللاب بالكابل.', ''], [s.can.tether ? 'افتح إعدادات مشاركة الإنترنت وشغّل «الاتصال عبر USB».' : 'على الموبايل افتح «نقطة الاتصال ومشاركة الإنترنت» وشغّل «الاتصال عبر USB».', 'بتحوّل الكابل لشبكة بين الجهازين.'], ['افتح OWLSHARE على الجهازين.', 'كل واحد هيظهر للتاني ومكتوب تحته «كابل USB».']].map(([a, b], i) => html`<div class="step"><span class="no">${i + 1}</span><div><b style="font-weight:500">${a}</b>${b && html`<div class="sub">${b}</div>`}</div></div>`)}
  ${s.can.tether && html`<button class="b p" onClick=${() => ask('tether')}>افتح الإعدادات</button>`}
  <div class="note"><${I} n="info"/><span>كابل USB 3 مع موبايل بيدعمه أسرع بكتير من كابل الشحن العادي. ولو الواي فاي شغال معاه، OWLSHARE بيستخدم الاتنين سوا.</span></div>
  <div class="note"><${I} n="info"/><span>طول ما الاتصال عبر USB شغال، اللاب ممكن يستخدم نت الموبايل. اقفله لما تخلص.</span></div></div></${Sheet}>`

// ---- the app itself, for a phone that lacks it

function Give({ s }) {
  const [at, setAt] = useState([]), d = s.direct, on = d.state === 'on'
  const [same, setSame] = useState(s.nets.length > 0 && !on)
  useEffect(() => { let on = true; ask('app', { on: true }).then(r => on && r.ok && setAt(r.v)); return () => { on = false } }, [d.state, s.nets.map(n => n.a).join()])
  useEffect(() => () => { raw('app', { on: false }) }, [])
  const url = at[0] && 'http://' + at[0] + '/', way = !same && on
  const esc = t => t.replace(/([\\;,:"])/g, '\\$1')
  const [step, setStep] = useState(1)
  return html`<${Sheet} title="ابعت OWLSHARE لجهاز مش عليه"><div class="body">
    ${s.can.direct && html`<${Seg} v=${same ? 'a' : 'b'} set=${async v => { setSame(v === 'a'); if (v === 'b' && !on) { if (s.perm.near === 'no') { const r = await ask('perm', { k: 'near' }); if (!r.ok || !r.v) return say(WHY.perm) } ask('direct', { on: true }) } }} of=${[['a', 'على نفس الواي فاي'], ['b', 'من غير واي فاي']]}/>`}
    ${same ? url && s.nets.length ? html`<${Qr} t=${url}/><p class="sub" style="text-align:center">افتح كاميرا الجهاز التاني على الكود، ودوس على اللينك، وبعدها «نزّل».</p><div class="code" style="font-size:18px;letter-spacing:.02em">${at[0]}</div>` : html`<div class="none"><${I} n="wifi"/><p>مفيش واي فاي دلوقتي. اختار «من غير واي فاي».</p></div>`
      : way && url ? html`<${Seg} v=${step} set=${setStep} of=${[[1, '1. ادخل الشبكة'], [2, '2. نزّل التطبيق']]}/>
        ${step === 1 ? html`<${Qr} t=${`WIFI:T:WPA;S:${esc(d.ssid)};P:${esc(d.pass)};;`}/><p class="sub" style="text-align:center">بكاميرا الموبايل التاني امسح الكود ودوس «اتصال». لو قال إن الشبكة من غير نت، خليه متصل.</p><div class="code" style="font-size:17px;letter-spacing:.02em">${d.ssid}<br/>${d.pass}</div><button class="b p" onClick=${() => setStep(2)}>دخل على الشبكة</button>`
          : html`<${Qr} t=${url}/><p class="sub" style="text-align:center">امسح الكود ده كمان ودوس على اللينك، وبعدها «نزّل».</p><div class="code" style="font-size:18px;letter-spacing:.02em">${at[0]}</div>`}`
        : d.state === 'fail' ? html`<div class="none"><${I} n="bolt"/><p>${WHY[d.why] || WHY.no}</p></div>` : html`<${Busy} t="بشغّل الوصلة المباشرة..."/>`}
    ${s.web.apps > 0 ? html`<div class="note" style="color:var(--white)"><${I} n="ok"/><span>اتحمّل ${many(s.web.apps, 'مرة', 'مرتين', 'مرات', 'مرة')}. باقي إن صاحب الجهاز يفتح الملف ويوافق على التثبيت.</span></div>` : html`<div class="note"><${I} n="info"/><span>أول مرة أندرويد هيطلب من صاحب الموبايل يسمح للمتصفح بتثبيت التطبيقات، وده طبيعي.</span></div>`}
    ${s.can.shareApp && html`<button class="b" onClick=${() => ask('share-app')}><${I} n="share"/>ابعته ببلوتوث أو تطبيق تاني</button>`}</div></${Sheet}>`
}

// ---- a browser on the other side

function WebSheet({ s, p }) {
  const [u, setU] = useState([]), [t, setT] = useState('')
  const start = async x => { const r = await ask('web', { text: x === undefined ? t : x }); if (r.ok) setU(r.v) }
  useEffect(() => { if (s.web.on || p.go) start() }, [s.basket.n, s.nets.map(n => n.a).join(), s.direct.state])
  return html`<${Sheet} title="من المتصفح"><div class="body">${s.web.on && u[0] ? html`<${Qr} t=${u[0]}/><p class="sub" style="text-align:center">أي جهاز على نفس الشبكة، آيفون أو غيره، يمسح الكود ويفتح الصفحة. منها ينزّل اللي اخترته، ومنها يبعتلك.</p><div class="code" style="font-size:16px;letter-spacing:0;overflow-wrap:anywhere">${u[0]}</div>
    <div class="card list"><div class="row"><${I} n="down"/><div class="t"><b>${s.web.files ? 'متاح للتنزيل: ' + filesOf(s.web.files) : 'مفيش حاجة للتنزيل'}</b><small>${s.web.files ? html`<bdi>${sizeOf(s.web.bytes)}</bdi>` : 'يقدر يبعتلك بس'}</small></div><button class="b s" onClick=${choose}>${s.web.files ? 'زوّد' : 'اختار'}</button></div>
    <div class="row"><${I} n="move"/><div class="t"><b>${s.web.live ? 'فيه جهاز فاتح الصفحة' : 'مستني حد يفتح الصفحة'}</b><small>نزل <bdi>${sizeOf(s.web.sent)}</bdi>، ووصلك <bdi>${sizeOf(s.web.got)}</bdi></small></div></div></div>
    <button class="b" onClick=${() => { ask('web-off'); close_() }}>اقفل الصفحة</button>` : html`<div class="none" style="padding:20px"><${I} n="web"/><p>الجهاز التاني يفتح صفحة في المتصفح من غير ما ينزّل حاجة، ينزّل منها أو يبعتلك. تنفع للآيفون والتابلت وأي لاب.</p></div><button class="b p" onClick=${() => start('')}>افتح الصفحة</button>`}
    <div class="note"><${I} n="lock"/><span>الصفحة دي بتشتغل بس لحد ما تقفلها، والنقل من المتصفح مش متشفّر. للحاجات الخاصة استخدم التطبيق على الجهازين.</span></div></div></${Sheet}>`
}

// ---- settings

function Settings({ s }) {
  const st = s.set, set = (k, v) => ask('set', { k, v }), c = s.can
  const row = (n, a, b, end, f) => html`<${f ? 'button' : 'div'} class="row" onClick=${f}><${I} n=${n}/><div class="t"><b>${a}</b>${b && html`<small>${b}</small>`}</div>${end}</${f ? 'button' : 'div'}>`
  const nx = html`<${I} n="next"/>`
  return html`<div class="page"><div class="card list">${row(devIcon(s.me.type), html`<bdi>${s.me.name}</bdi>`, 'الاسم اللي الأجهزة التانية بتشوفه', html`<${I} n="edit"/>`, () => open_('name'))}
    ${row('dir', 'مكان الحفظ', html`<bdi class="ltr" style="overflow-wrap:anywhere">${placeOf(s.me.save)}</bdi>، فاضي <bdi>${sizeOf(s.me.free)}</bdi>`, nx, () => c.native ? ask('choose-save') : s.perm.files === 'yes' ? open_('save') : ask('perm', { k: 'files' }))}</div>
    <div class="lab">الاستلام</div><div class="card list">${row('shield', 'الأجهزة الموثوقة تبعت على طول', 'من غير ما أسألك كل مرة', html`<${Sw} on=${st.auto !== false} label="استلام تلقائي من الموثوقين" set=${v => set('auto', v)}/>`)}
      ${c.bg && row('bolt', 'يفضل جاهز يستلم في الخلفية', 'هيفضل فيه إشعار صغير طول ما هو شغال', html`<${Sw} on=${!!st.bg} label="يفضل جاهز في الخلفية" set=${v => set('bg', v)}/>`)}
      ${row('eye', 'اخفي الجهاز ده', 'محدش يشوفه إلا اللي معاه الكود', html`<${Sw} on=${!!st.hidden} label="اخفي الجهاز" set=${v => set('hidden', v)}/>`)}</div>
    <div class="lab">السرعة</div><div class="card list">${c.lift && row('bolt', 'انقل للوصلة المباشرة تلقائيًا', 'لو الملفات كبيرة بين موبايلين على واي فاي، ولو طلعت أبطأ يرجع لوحده', html`<${Sw} on=${st.lift !== false} label="وصلة مباشرة تلقائية" set=${v => set('lift', v)}/>`)}${row('usb', 'كابل USB', 'خطوات التوصيل بين موبايل ولاب', nx, () => open_('usb'))}</div>
    ${(c.firewall || c.shell || c.tray || c.autorun) && html`<div class="lab">ويندوز</div><div class="card list">
      ${c.firewall && row('shield', 'جدار الحماية', s.fw ? 'مسموح لـ OWLSHARE' : 'اسمح لـ OWLSHARE عشان الأجهزة توصلك أسرع', s.fw ? html`<${I} n="ok"/>` : html`<button class="b s" onClick=${() => ask('firewall')}>اسمح</button>`)}
      ${c.shell && row('dir', 'زرار في قايمة كليك يمين', '«ابعت بـ OWLSHARE» على أي ملف أو فولدر', html`<${Sw} on=${s.shell} label="كليك يمين" set=${v => ask('shell', { on: v })}/>`)}
      ${c.tray && row('down', 'يفضل شغال لما أقفل الشباك', 'هتلاقيه جنب الساعة وبيستلم', html`<${Sw} on=${!!st.tray} label="يفضل شغال" set=${v => set('tray', v)}/>`)}
      ${c.autorun && row('play', 'يفتح مع ويندوز', '', html`<${Sw} on=${s.autorun} label="يفتح مع ويندوز" set=${v => ask('autorun', { on: v })}/>`)}</div>`}
    ${s.known.length > 0 && html`<div class="lab">أجهزة موثوقة</div><div class="card list">${s.known.map(k => html`<div class="row"><${I} n=${devIcon(k.type)}/><div class="t"><b><bdi>${k.name}</bdi></b></div><button class="b s" onClick=${() => ask('trust', { id: k.id, on: false })}>الغي الثقة</button></div>`)}</div>`}
    <div class="lab">الشكل</div><div class="card list">${row('move', s.me.type === 'phone' ? 'حركة واهتزاز' : 'حركة', s.calm || still.matches ? 'الحركة مقفولة من إعدادات الجهاز نفسه' : 'العين والملفات بتتحرك وقت النقل', html`<${Sw} on=${st.lively !== false} label="حركة" set=${v => set('lively', v)}/>`)}</div>
    <div class="lab">أجهزة من غير التطبيق</div><div class="card list">${row('share', 'ابعت OWLSHARE لجهاز تاني', 'ينزّله منك من غير نت', nx, () => open_('give'))}${row('web', 'من المتصفح', 'آيفون أو أي جهاز، ينزّل ويبعت من صفحة', nx, () => open_('web'))}</div>
    <div class="card" style="text-align:center;padding:26px 16px 22px"><img src="owl.png" width="84" height="84" alt=""/><div class="word" style="font-size:24px"><b>OWL</b><i>SHARE</i></div><div class="sub ltr">${s.me.ver}</div><img src="by.png" width="124" alt="by OWLEMAR" style="margin:16px auto 10px;display:block"/><div class="sub ltr">© 2026 OWLEMAR</div><div class="sub ltr">Mohamed Atef Emara</div></div></div>`
}

function Name({ s }) { const [v, setV] = useState(s.me.name); const ok = async () => { if (v.trim()) { await ask('set', { k: 'name', v: v.trim().slice(0, 40) }); close_() } }; return html`<${Sheet} title="اسم الجهاز"><div class="body"><input class="in" value=${v} maxlength="40" onInput=${e => setV(e.target.value)} onKeyDown=${e => e.key === 'Enter' && ok()} dir="auto"/><button class="b p" disabled=${!v.trim()} onClick=${ok}>احفظ</button></div></${Sheet}>` }

function Save({ s }) {
  const [at, setAt] = useState(null), [l, setL] = useState(null), root = s.roots.find(r => at && (at === r.p || at.startsWith(r.p + '/')))
  useEffect(() => { if (at) { setL(null); ask('ls', { path: at }).then(r => r.ok ? setL(r.v.items.filter(x => x.d)) : setAt(null)) } }, [at])
  return html`<${Sheet} title="مكان الحفظ" full foot=${at && html`<button class="b p w" onClick=${async () => { const r = await ask('save-to', { path: at }); if (r.ok) close_() }}>احفظ هنا</button>`}><div class="body" style="flex:1">
    ${!at ? html`<div class="card list">${s.roots.map(r => html`<button class="row" onClick=${() => setAt(r.p)}><${I} n=${r.k || 'dir'}/><div class="t"><b>${r.n}</b>${r.free > 0 && html`<small>فاضي <bdi>${sizeOf(r.free)}</bdi></small>`}</div><${I} n="next"/></button>`)}</div><button class="b" onClick=${async () => { const r = await ask('save-to', { path: '' }); if (r.ok) close_() }}>ارجع للمكان الأصلي</button>`
      : html`<div class="crumbs"><button onClick=${() => setAt(null)}>الأماكن</button><button onClick=${() => setAt(root.p)}>${root.n}</button>${at.slice(root.p.length).split('/').filter(Boolean).map((x, i, a) => html`<button onClick=${() => setAt(root.p + '/' + a.slice(0, i + 1).join('/'))}><bdi>${x}</bdi></button>`)}</div>
      ${!l ? html`<${Busy} t="بفتح الفولدر..."/>` : l.length ? html`<div class="card list">${l.map(x => html`<button class="row" onClick=${() => setAt(x.p)}><${I} n="dir"/><div class="t"><b><bdi>${nm(x.n)}</bdi></b></div><${I} n="next"/></button>`)}</div>` : html`<div class="none"><p>مفيش فولدرات جواه. تقدر تحفظ هنا.</p></div>`}`}</div></${Sheet}>`
}

// ---- things dropped from the desktop

async function dropped(e, to) {
  e.preventDefault(); setDrag(false); if (stage) stage.hover()
  const fs = [...(e.dataTransfer.files || [])], t = e.dataTransfer.getData('text/plain')
  if (!fs.length && t) return open_('text', { to })
  if (window.chrome && chrome.webview && chrome.webview.postMessageWithAdditionalObjects) { const id = ++calls; const p = new Promise(f => waiting.set(id, f)); chrome.webview.postMessageWithAdditionalObjects('drop:' + id, fs); const r = await p; if (r.ok && to) sendTo([to]); return }
  // A plain browser hides where things are, so their content is handed over instead.
  const es = [...e.dataTransfer.items].map(i => i.webkitGetAsEntry && i.webkitGetAsEntry()).filter(Boolean), batch = Math.random().toString(36).slice(2), l = []
  const walk = async (x, p) => { if (x.isFile) l.push([p + x.name, await new Promise((a, b) => x.file(a, b))]); else { l.push([p + x.name + '/', null]); const r = x.createReader(); for (let k; (k = await new Promise((a, b) => r.readEntries(a, b))).length;) for (const y of k) await walk(y, p + x.name + '/') } }
  say('بجهّز اللي رميته...')
  for (const x of es) await walk(x, '')
  if (!es.length) for (const f of fs) l.push([f.name, f])
  for (const [p, f] of l) await fetch(`/api/drop?b=${batch}&p=${encodeURIComponent(p)}&t=${f ? f.lastModified : 0}`, { method: 'POST', headers: { 'x-owl': KEY }, body: f || '' })
  await ask('drop-done', { b: batch }); note = ''; if (to) sendTo([to])
}
let setDrag = () => { }

// ---- all together

const SHEETS = { pick: Pick, choose: Choose, basket: Basket, dev: Dev, meet: Meet, take: Take, usb: Usb, give: Give, web: WebSheet, name: Name, save: Save, text: ({ s, p }) => html`<${Sheet} title="ابعت كلام أو لينك"><div class="body"><${TextTo} s=${s} p=${p}/></div></${Sheet}>` }

function Root() {
  const [s, setS] = useState(S), [, tick] = useState(0), [multi, setMulti] = useState(null), [drag, setD] = useState(false), [wide, setWide] = useState(typing())
  redraw = () => tick(x => x + 1); setMultiOut = setMulti; setDrag = setD
  useEffect(() => { listeners.add(setS); if (S) setS(S); else if (window.Owl) raw('state').then(r => r.ok && owl.state(r.v)); return () => listeners.delete(setS) }, [])
  useEffect(() => { const f = () => setWide(typing()); addEventListener('resize', f); return () => removeEventListener('resize', f) }, [])
  // A waiting screen that was open when the app was last closed isn't open now.
  useEffect(() => { if (s && s.waiting && !sheets.some(x => x.n === 'take')) raw('wait', { on: false }) }, [!s])
  useEffect(() => { if (!s) return; const x = document.getElementById('splash'), t = setTimeout(() => x.classList.add('gone'), Math.max(0, 1500 - performance.now())); return () => clearTimeout(t) }, [!s])
  useEffect(() => {
    let n = 0
    const a = e => { e.preventDefault(); n++; setD(true) }, b = () => { if (--n <= 0) { n = 0; setD(false); if (stage) stage.hover() } }, c = e => { e.preventDefault(); if (stage) stage.hover(e.clientX, e.clientY) }, d = e => { n = 0; dropped(e, stage && stage.under(e.clientX, e.clientY) || undefined) }
    addEventListener('dragenter', a); addEventListener('dragleave', b); addEventListener('dragover', c); addEventListener('drop', d)
    const k = e => { if (e.key === 'Escape') owl.up() }, p = e => { if (/INPUT|TEXTAREA/.test(document.activeElement.tagName)) return; const t = e.clipboardData && e.clipboardData.getData('text'); if (t && !sheets.length) open_('text') }
    addEventListener('keydown', k); addEventListener('paste', p)
    return () => { removeEventListener('dragenter', a); removeEventListener('dragleave', b); removeEventListener('dragover', c); removeEventListener('drop', d); removeEventListener('keydown', k); removeEventListener('paste', p) }
  }, [])
  useEffect(() => {
    if (!s) return
    document.documentElement.classList.toggle('calm', !lively())
    for (const [k, j] of changes(s)) {
      if (stage) stage.event(k, j)
      feel(k === 'done' ? 2 : k === 'bad' ? 3 : 0)
      if (k === 'done') { const me = landed = { t: j.out ? 'اتبعت' : 'وصل', k: j.id }; setTimeout(() => { if (landed === me) { landed = null; redraw() } }, 2600); redraw() }
    }
  }, [s])
  if (!s) return null
  if (multi && !s.basket.n) setTimeout(() => setMulti(null))
  const offers = s.jobs.filter(j => !j.out && j.state === 'ask'), busy = s.jobs.filter(j => live(j) && j.state !== 'ask' || j.state === 'held').length
  const T = [['home', 'الرئيسية', 'home'], ['moves', 'النقل', 'move'], ['set', 'الإعدادات', 'cog']]
  const nav = html`<nav>${T.filter(x => !wide || x[0] !== 'home').map(([k, l, i]) => { const on = wide && tab === 'home' ? k === 'moves' : tab === k; return html`<button class=${on ? 'on' : ''} aria-current=${on} onClick=${() => go(k)}><${I} n=${i}/>${l}${k === 'moves' && busy > 0 && html`<span class="dot">${busy}</span>`}</button>` })}</nav>`
  const top = html`<header><div class="word"><b>OWL</b><i>SHARE</i></div><button class="icon" aria-label="وصّل بكود" onClick=${() => open_('meet')}><${I} n="qr"/></button><button class="icon" aria-label="ابعت التطبيق" onClick=${() => open_('give')}><${I} n="share"/></button></header>`
  const sky = html`<${Sky} s=${s} multi=${multi} setMulti=${setMulti}/>`
  const dock = html`<div class="dock"><${Tray} s=${s} multi=${multi} setMulti=${setMulti}/></div>`
  const sh = sheets[sheets.length - 1], Sh = sh && SHEETS[sh.n]
  return html`<div class=${'shell' + (wide ? ' wide' : '')}>${top}
    ${wide ? html`<main>${sky}<div class="side">${dock}${tab === 'set' ? html`<${Settings} s=${s}/>` : html`<${Moves} s=${s}/>`}${nav}</div></main>`
      : html`<main>${tab === 'home' ? html`${sky}${dock}` : tab === 'moves' ? html`<${Moves} s=${s}/>` : html`<${Settings} s=${s}/>`}</main>${nav}`}
    ${Sh && html`<${Sh} key=${sheets.length + sh.n} s=${s} p=${sh.p}/>`}
    ${offers[0] && html`<${Offer} key=${offers[0].id} j=${offers[0]} s=${s}/>`}
    ${drag && html`<div class="drop"><span>${s.peers.length ? 'ارميها على الجهاز اللي عايزه' : 'ارميها هنا'}</span></div>`}
    ${note && html`<div class="toast" role="status" key=${noteAt} onClick=${() => { note = ''; redraw() }}>${note}${noteBack && html`<button onClick=${e => { e.stopPropagation(); noteBack() }}>تراجع</button>`}</div>`}</div>`
}

// The lattice of the family's opening picture.
{ let p = '', q = ''; for (let i = -4; i < 14; i++) { p += `M${i * 97 - 60} -20l420 330`; q += `M${i * 97 + 330} -20l-420 330` }
  document.querySelector('.lattice').innerHTML = `<defs><clipPath id="lc"><path d="M0 0H1080V62L500 160 0 246z"/></clipPath></defs><g clip-path="url(#lc)" fill="none"><path d="${q}" stroke="#1a1c1f" stroke-width="13" stroke-dasharray="62 26"/><path d="${p}" stroke="#282b2f" stroke-width="15"/><path d="M0 3H1080M0 156H560" stroke="#222528" stroke-width="10"/></g>` }

// A WebView that was never updated leaves no space between things in a row.
{ const x = document.createElement('div'); x.style.cssText = 'position:absolute;display:flex;flex-direction:column;row-gap:9px;visibility:hidden'; x.innerHTML = '<i></i><i></i>'; document.body.append(x); if (x.offsetHeight < 9) document.documentElement.classList.add('old'); x.remove() }
render(html`<${Root}/>`, document.getElementById('app'))
if (window.Owl) window.Owl.ready()

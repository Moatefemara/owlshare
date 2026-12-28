'use strict'
// Everything that moves: the owl, the devices around it, the files in the air, and what a finger can do to them.

const still = matchMedia('(prefers-reduced-motion: reduce)')
const lively = () => !(S && (S.calm || S.set && S.set.lively === false)) && !still.matches
/** A light touch in the hand: 0 a tick, 1 a landing, 2 all is well, 3 not so well. */
const feel = k => { if (window.Owl && window.Owl.feel && !(S && S.set && S.set.lively === false)) window.Owl.feel(k) }
const hold = (v, a, b) => Math.max(a, Math.min(b, v))

/** The gaze, the lids and the plates are moved from here, so a glance costs no more than the glance. */
function Stage(box, cv, owl) {
  const D = new Map(), g = cv.getContext('2d'), eye = owl.querySelector('.eye'), lid = owl.querySelector('.lid'), low = owl.querySelector('.low'), spin = owl.querySelector('.round')
  let A = { G: null, peers: [], jobs: [], big: false, asleep: false }, on = true, timer = 0, raf = 0, last = 0, drawn = 0, awake = performance.now(), born = awake, used = awake
  let pace = 16, weak = false, again = 0, rest0 = 6000, waves = [], bits = [], flying = null, held = null, aimAt = '', hoverAt = null
  const e = { x: 0, y: 0, tx: 0, ty: 0, lid: 0, joy: 0, a: 0, va: 0, wide: 1, pin: 0, glance: 0, blink: awake + 1600 }, o = { y: 0, vy: 0, r: 0, vr: 0, s: 1, vs: 0 }
  let mood = '', moodEnd = 0, moodAt = 0, meet = null
  const now = () => performance.now(), base = () => (A.big ? 96 : 74) * (A.G ? A.G.k : 1), ring = () => A.big ? 37 : 31
  const feelMood = (m, ms) => { mood = m; moodAt = now(); moodEnd = moodAt + ms; kick(ms + 300) }

  const kick = (ms = 700) => { used = now(); awake = Math.max(awake, now() + ms); next(true) }
  function next(soon) {
    if (!on || document.hidden) return
    if (soon) { clearTimeout(timer); timer = 0; if (!raf) raf = requestAnimationFrame(frame); return }
    if (raf || timer) return
    const t = now()
    if (!lively()) return
    if (t < awake || held || flying || bits.length || waves.length) { raf = requestAnimationFrame(frame); return }
    if (sheets.length) { last = 0; timer = setTimeout(() => { timer = 0; next(true) }, 400); return }
    if (A.jobs.some(j => j.state === 'run')) { if (weak) { last = 0; timer = setTimeout(() => { timer = 0; next(true) }, 900) } else raf = requestAnimationFrame(frame); return }
    // At rest the picture breathes at a slow pace, and after a while it only blinks.
    last = 0
    timer = setTimeout(() => { timer = 0; next(true) }, t - used < 25000 ? 80 : Math.max(40, Math.min(e.blink, e.glance) - t))
  }

  function frame(t) {
    raf = 0
    if (!on) return
    const move = lively(), run = A.jobs.filter(j => j.state === 'run'), hot = t < awake || held || flying || hoverAt || bits.length || waves.length
    // A phone that can't keep up with its own screen keeps its strength for the transfer: the picture goes still.
    // It is tried again after a while, later each time, and the next transfer starts from what this one showed.
    if (!run.length) { weak = false; pace = 16 }
    else if (t < again) weak = true
    else if (weak) { weak = false; pace = 16; last = 0 }
    else if (last) { pace += (Math.min(120, t - last) - pace) * .06; if (pace > 32) { weak = true; again = t + rest0; rest0 = Math.min(rest0 * 8, 300000) } }
    document.documentElement.classList.toggle('weak', weak)
    const was = last
    last = t
    // The transfer comes first: thirty pictures a second look the same for files in the air, and a screen that already misses some gets fewer still.
    // Only what a finger holds gets every one.
    if (move && run.length && !held && !flying && !hoverAt && t - drawn < (pace > 21 ? 46 : 30)) return next()
    const gone = Math.min(.3, drawn && was ? (t - drawn) / 1000 : .016), rest = !hot && !run.length && t - used > 25000
    drawn = t
    if (!A.G || document.hidden) return
    // In small steps, so that a phone drawing few pictures still moves things at the same pace.
    for (let left = gone; left > .001; left -= .034) { const dt = Math.min(.034, left); devices(t, dt, move && !weak, rest); pose(t, dt, move && !weak, run) }
    // Standing still, the picture is painted again only when something in it is different, not at every word from the engine.
    const look = lively() ? '' : [A.G.cx, A.G.cy, A.G.k, A.big, A.asleep, cv.clientWidth, cv.clientHeight, devicePixelRatio, aimAt, waves.length, bits.length, ...A.peers.map(p => { const d = D.get(p.id); return p.id + p.on + (d && d.x) + ',' + (d && d.y) }), ...A.jobs.map(j => j.id + j.peer + j.state + j.out + files(j))].join()
    if (!look || look !== painted) picture(t, Math.min(.12, gone), move && !weak, run)
    painted = look
    if (flying) flying.step(t)
    next()
  }

  let painted = ''
  /** How many files are in the air: more on a faster road. */
  const pull = j => hold(Math.log2(1 + j.speed / 1e6) / 8, 0, 1), files = j => j.speed > 0 || j.state === 'pause' ? 2 + Math.round(4 * pull(j)) : 0
  function devices(t, dt, move, rest) {
    let i = 0
    for (const p of A.peers) {
      const h = A.G.l[i], d = D.get(p.id); i++
      if (!d || !h) continue
      let gx = h[0], gy = h[1]
      if (move && !rest) { const k = (t - born) / 1000 + i * 1.7; gx += Math.sin(k * .7) * 3; gy += Math.cos(k * .55) * 3 }
      const at = flying && flying.live ? flying.at() : hoverAt
      if (at && !d.held && p.id !== 'web') { const dx = at[0] - d.x, dy = at[1] - d.y, q = Math.hypot(dx, dy); if (q < 150) { gx += dx / q * 16 * (1 - q / 150) * 2; gy += dy / q * 16 * (1 - q / 150) * 2 } }
      if (d.held) { d.vx = (d.px - d.x) * 20; d.vy = (d.py - d.y) * 20; d.x = d.px; d.y = d.py }
      else if (!move) { d.x = gx; d.y = gy; d.vx = d.vy = 0 }
      else { d.vx += ((gx - d.x) * 90 - d.vx * 11) * dt; d.vy += ((gy - d.y) * 90 - d.vy * 11) * dt; d.x += d.vx * dt; d.y += d.vy * dt; if (Math.abs(d.vx) + Math.abs(d.vy) > 24) awake = Math.max(awake, t + 60) }
      const big = d.held || aimAt === p.id ? 1.12 : 1
      if (move) { d.sv += ((big - d.s) * 260 - d.sv * 17) * dt; d.s += d.sv * dt } else d.s = big
      const a = move ? hold((t - d.born) / 260, 0, 1) : 1
      if (a < 1) awake = Math.max(awake, t + 60)
      d.el.style.transform = `translate(${d.x.toFixed(2)}px,${d.y.toFixed(2)}px) translate(-50%,-${ring()}px) scale(${(d.s * (.4 + .6 * a)).toFixed(3)})`
      d.el.style.opacity = a
    }
  }

  function pose(t, dt, move, run) {
    const G = A.G, m = t < moodEnd ? mood : A.asleep ? 'sleep' : run.length ? 'work' : A.jobs.some(j => j.state === 'lost') ? 'lost' : A.jobs.some(j => j.state === 'pause') ? 'wait' : A.peers.length ? '' : 'seek'
    const to = (x, y) => { const d = Math.max(50, Math.hypot(x - G.cx, y - G.cy)); e.tx = (x - G.cx) / d; e.ty = (y - G.cy) / d }
    const f = flying && flying.live ? flying.at() : hoverAt
    let lo = 0, up = 0, wide = 1
    if (f) { to(f[0], f[1]); wide = 1.28 }
    else if (held) { const d = D.get(held); if (d) to(d.x, d.y) }
    else if (t < e.pin) { /* where a finger was */ }
    else if (meet && t < meet.end && D.get(meet.id)) { const d = D.get(meet.id); to(d.x, d.y); wide = 1.22 }
    else if (m === 'work') { const j = run[0], d = D.get(j.peer); if (d) { const k = move ? .55 + .45 * Math.sin(t / 420) : 1, x = d.x, y = d.y; to(x, y); e.tx *= k; e.ty *= k } }
    else if (m === 'seek') { const k = (t - born) / 1000; e.tx = move ? Math.sin(k * 1.3) * .9 : 0; e.ty = move ? -.1 + .3 * Math.cos(k * .9) : 0 }
    else if (m === 'sleep') { e.tx = 0; e.ty = .5 }
    else if (t > e.glance) {
      // Now and then it looks at one of the devices, or at nothing much.
      const l = [...D.values()], r = Math.random()
      if (!move || r < .4 || !l.length) e.tx = e.ty = 0; else { const d = l[Math.floor(Math.random() * l.length)]; to(d.x, d.y); e.tx *= .8; e.ty *= .8 }
      e.glance = t + 1400 + Math.random() * 2600; awake = Math.max(awake, move ? t + 350 : 0)
    }
    if (m === 'sleep') up = .6 + (move ? .07 * Math.sin(t / 900) : 0)
    if (m === 'wait') up = .42
    if (m === 'sad') { up = .5; e.ty = .7; e.tx = 0 }
    if (m === 'joy') { lo = 1; wide = 1.2; e.ty = -.35; e.tx = 0 }
    if (m === 'go' || m === 'lost') wide = m === 'go' ? 1.32 : .78
    const q = move ? 1 - Math.pow(.001, dt * 1.7) : 1
    e.x += (e.tx - e.x) * q; e.y += (e.ty - e.y) * q; e.joy += (lo - e.joy) * (move ? .28 : 1); e.wide += (wide - e.wide) * (move ? .25 : 1); e.lid += (up - e.lid) * (move ? .2 : 1)
    let shut = e.lid
    if (move && m !== 'sleep' && m !== 'joy') { const b = t - e.blink; if (b >= 0 && b < 220) { shut = Math.max(shut, 1 - Math.abs(b - 110) / 110); awake = Math.max(awake, t + 60) } else if (b >= 220) e.blink = t + 2400 + Math.random() * 3800 }
    // Everything is a share of the mark's own size, whatever that is on this screen.
    eye.style.transform = `translate(${(e.x * 40).toFixed(2)}%,${(e.y * 38).toFixed(2)}%) scale(${e.wide.toFixed(3)})`
    lid.style.transform = `translateY(${(shut * 100 - 100).toFixed(1)}%) rotate(${(12 - 12 * shut).toFixed(1)}deg)`
    low.style.transform = `translateY(${(100 - Math.max(e.joy * 46, shut * 12)).toFixed(1)}%)`
    turn(t, dt, move, m, run)
    if (move) {
      let ty = 0, tr = 0
      if (m === 'work') ty = Math.sin(t / 260) * 1.6
      if (m === 'sleep') ty = Math.sin(t / 900) * 2
      if (m === 'sad') tr = Math.sin((t - moodAt) / 60) * Math.max(0, 1 - (t - moodAt) / 500) * 9
      if (m === 'lost') tr = Math.sin(t / 90) * 2.5
      if (f) { tr = hold((f[0] - G.cx) / 30, -7, 7) }
      if (m === 'joy' && t - moodAt > 420 && !o.two) { o.two = 1; o.vy = -190 }
      o.vy += ((ty - o.y) * 170 - o.vy * 12) * dt; o.y += o.vy * dt; o.vr += ((tr - o.r) * 170 - o.vr * 14) * dt; o.r += o.vr * dt
    } else { o.y = o.r = o.vy = o.vr = 0 }
    const k = hold(o.y / 90, -.12, .1)
    owl.style.transform = `translate(${G.cx}px,${G.cy}px) translate(-50%,-50%) translateY(${o.y.toFixed(2)}px) rotate(${o.r.toFixed(2)}deg) scale(${(G.k * (1 + k * .6)).toFixed(3)},${(G.k * (1 - k)).toFixed(3)})`
  }

  /** A sheet of paper, the way a file looks from far away. */
  function page(x, y, s, r, a) {
    g.save(); g.translate(x, y); g.rotate(r); g.scale(s, s); g.globalAlpha = a; g.fillStyle = '#f6f7f8'
    g.beginPath(); g.moveTo(-3.6, -4.8); g.lineTo(1.4, -4.8); g.lineTo(3.6, -2.5); g.lineTo(3.6, 4.8); g.lineTo(-3.6, 4.8); g.closePath(); g.fill()
    g.strokeStyle = '#7c828a'; g.lineWidth = .9; g.beginPath(); g.moveTo(-1.8, -.6); g.lineTo(1.8, -.6); g.moveTo(-1.8, 1.8); g.lineTo(1.8, 1.8); g.stroke(); g.restore()
  }

  /** The two plates go round as fast as the files really go, and come to rest where the mark rests. */
  function turn(t, dt, move, m, run) {
    if (!move) { if (!lively()) e.a = 0; e.va = 0 }
    else {
      let v = 0
      for (const j of run) v += j.speed || 0
      const q = hold(Math.log2(1 + v / 1e6) / 8, 0, 1)
      if (m === 'work' && v > 0) e.va += (50 + 520 * q * q + 130 * q - e.va) * Math.min(1, dt * 2.2)
      else if (m === 'go') e.va += (420 - e.va) * Math.min(1, dt * 5)
      else if (m === 'seek') e.va += (34 - e.va) * Math.min(1, dt * 2)
      else if (m === 'lost') e.va += (Math.sin(t / 240) * 90 - e.va) * Math.min(1, dt * 4)
      else if (m === 'wait') e.va -= e.va * Math.min(1, dt * 4)
      else {
        const left = (360 - e.a % 360) % 360
        if (left > .3 || e.va > 8) { e.va += (Math.max(16, Math.min(e.va, left * 2.4)) - e.va) * Math.min(1, dt * 9); if (left < 2 || left > 352 && e.va < 40) { e.a = 0; e.va = 0 } else awake = Math.max(awake, t + 60) }
      }
      e.a = (e.a + e.va * dt) % 360
    }
    const s = `rotate(${(-e.a).toFixed(2)}deg)`
    if (spin.style.transform !== s) spin.style.transform = s
  }
  function picture(t, dt, move, run) {
    const G = A.G, r = Math.min(devicePixelRatio || 1, 2), w = cv.clientWidth, h = cv.clientHeight
    if (cv.width !== Math.round(w * r) || cv.height !== Math.round(h * r)) { cv.width = Math.round(w * r); cv.height = Math.round(h * r) }
    g.setTransform(r, 0, 0, r, 0, 0); g.clearRect(0, 0, w, h); g.lineCap = 'round'
    const b0 = base(), step = A.big ? 62 : 46
    g.lineWidth = 1
    for (let i = 0; i < 4; i++) { g.strokeStyle = `rgba(85,90,98,${.42 - i * .09})`; g.beginPath(); g.arc(G.cx, G.cy, b0 + i * step, 0, 7); g.stroke() }
    if (move && !A.jobs.length && !A.asleep && !A.peers.length) { const k = ((t - born) / 3600) % 1; g.strokeStyle = `rgba(233,235,238,${.34 * (1 - k)})`; g.lineWidth = 1.4; g.beginPath(); g.arc(G.cx, G.cy, b0 + k * step * 3.6, 0, 7); g.stroke() }
    waves = waves.filter(v => t - v.t < v.ms)
    for (const v of waves) { const k = hold((t - v.t) / v.ms, 0, 1), q = 1 - (1 - k) * (1 - k); g.strokeStyle = `rgba(240,242,244,${v.a * (1 - k)})`; g.lineWidth = 2; g.beginPath(); g.arc(v.x, v.y, v.r0 + (v.r1 - v.r0) * q, 0, 7); g.stroke() }
    for (const p of A.peers) {
      const d = D.get(p.id)
      if (!d) continue
      const dx = d.x - G.cx, dy = d.y - G.cy, l = Math.hypot(dx, dy) || 1, ux = dx / l, uy = dy / l, a = b0 - 3, b = l - ring() - 9 - Math.max(0, -uy) * (A.big ? 48 : 43)
      if (b <= a) continue
      const js = A.jobs.filter(j => j.peer === p.id), lost = js.some(j => j.state === 'lost')
      const x0 = G.cx + ux * a, y0 = G.cy + uy * a, x1 = G.cx + ux * b, y1 = G.cy + uy * b, mx = (x0 + x1) / 2 - d.vx * .05, my = (y0 + y1) / 2 - d.vy * .05
      g.strokeStyle = js.length || aimAt === p.id ? 'rgba(233,235,238,.5)' : 'rgba(85,90,98,.6)'; g.lineWidth = aimAt === p.id ? 2.2 : 1.3; g.setLineDash(lost || !js.length && !p.on ? [2, 6] : []); g.lineDashOffset = lost && move ? t / 30 : 0
      g.beginPath(); g.moveTo(x0, y0); g.quadraticCurveTo(mx, my, x1, y1); g.stroke(); g.setLineDash([])
      for (const j of js) if (j.state === 'run' && j.speed > 0 || j.state === 'pause') {
        // The pace in the air follows the real one: a slow road drips, a fast one streams.
        const q = pull(j), n = files(j), v = .26 + 1.15 * q
        let c = d.air.get(j.id)
        if (!c) d.air.set(j.id, c = { k: 0, v: 0 })
        if (move && j.state === 'run') { c.v += (v - c.v) * Math.min(1, dt * 3); const n0 = Math.floor(c.k * n); c.k += c.v * dt; if (Math.floor(c.k * n) !== n0) { if (j.out) d.sv += .5; else o.vy += 9 } }
        if (weak && lively()) continue
        for (let i = 0; i < n; i++) {
          let k = (c.k + i / n) % 1
          if (!j.out) k = 1 - k
          const u = 1 - k, x = u * u * x0 + 2 * u * k * mx + k * k * x1, y = u * u * y0 + 2 * u * k * my + k * k * y1, s = Math.sin(k * Math.PI), dir = j.out ? 1 : -1
          if (move && s > .2) { const len = 9 + 20 * q; g.strokeStyle = `rgba(233,235,238,${.28 * s})`; g.lineWidth = 2.4; g.beginPath(); g.moveTo(x - ux * dir * 6, y - uy * dir * 6); g.lineTo(x - ux * dir * (6 + len * s), y - uy * dir * (6 + len * s)); g.stroke() }
          page(x, y, .8 + .7 * s, Math.sin(c.k * 9 + i * 2) * .22, (j.state === 'pause' ? .4 : 1) * (.25 + .75 * s))
        }
      }
      for (const id of d.air.keys()) if (!js.some(j => j.id === id)) d.air.delete(id)
    }
    bits = bits.filter(b => t - b.t < b.ms)
    for (const b of bits) { b.vy += 260 * dt; b.x += b.vx * dt; b.y += b.vy * dt; b.r += b.w * dt; const k = (t - b.t) / b.ms; if (k >= 0) page(b.x, b.y, b.s, b.r, 1 - k * k) }
  }

  const wave = (x, y, r0, r1, ms, a = .5) => { if (lively()) waves.push({ x, y, r0, r1, ms, a, t: now() }) }
  const burst = (x, y, n) => { if (!lively() || weak) return; for (let i = 0; i < n; i++) { const a = -Math.PI / 2 + (Math.random() - .5) * 2.6, v = 90 + Math.random() * 150; bits.push({ x, y, vx: Math.cos(a) * v, vy: Math.sin(a) * v, r: Math.random() * 6, w: (Math.random() - .5) * 9, s: .7 + Math.random() * .6, t: now(), ms: 700 + Math.random() * 500 }) } }
  const local = (x, y) => { const r = box.getBoundingClientRect(); return [x - r.left, y - r.top] }
  const near = (x, y) => { let n = '', b = A.big ? 80 : 70; for (const [id, d] of D) if (id !== 'web') { const q = Math.hypot(d.x - x, d.y - y); if (q < b) { b = q; n = id } } return n }
  const mark = id => { if (id === aimAt) return; aimAt = id; for (const [k, d] of D) d.el.classList.toggle('over', k === id); if (id) feel(0) }

  const me = {
    update(a) {
      A = Object.assign({}, A, a)
      const ids = new Set(A.peers.map(p => p.id)), t = now(), first = !D.size && t - born < 900
      for (const id of [...D.keys()]) if (!ids.has(id)) D.delete(id)
      let i = 0
      for (const p of A.peers) { const el = box.querySelector(`[data-dev="${p.id}"]`), d = D.get(p.id); if (el) { if (d) d.el = el; else { D.set(p.id, { el, x: A.G.cx, y: A.G.cy, vx: 0, vy: 0, s: 1, sv: 0, born: t + (first ? 120 + i * 80 : 0), air: new Map() }); if (!first) { meet = { id: p.id, end: t + 1500 }; wave(A.G.cx, A.G.cy, 40, base() + 90, 900) } kick(1200) } } i++ }
      if (lively()) next(); else { cancelAnimationFrame(raf); raf = requestAnimationFrame(frame) }
    },
    off() { on = false; clearTimeout(timer); cancelAnimationFrame(raf); if (flying) flying.end(); document.documentElement.classList.remove('weak') },
    /** The eyes turn to a point on the screen, for a moment. */
    look(x, y, ms = 1100) { if (!A.G) return; [x, y] = local(x, y); const d = Math.max(60, Math.hypot(x - A.G.cx, y - A.G.cy)); e.tx = (x - A.G.cx) / d; e.ty = (y - A.G.cy) / d; e.pin = now() + ms; if (lively()) { used = now(); awake = Math.max(awake, used + 260); next(true) } },
    ping() { feel(0); e.blink = now(); o.vy = -120; wave(A.G.cx, A.G.cy, 40, base() + 190, 1100, .6); kick(900) },
    event(k, j) {
      if (!A.G) return
      const d = D.get(j.peer), x = d ? d.x : A.G.cx, y = d ? d.y : A.G.cy
      if (k === 'start') { feelMood('go', 700); o.vy = -210; wave(j.out ? A.G.cx : x, j.out ? A.G.cy : y, 34, base() + 60, 800) }
      if (k === 'done') { feelMood('joy', 1700); o.two = 0; o.vy = -250; const bx = j.out ? x : A.G.cx, by = j.out ? y : A.G.cy; wave(bx, by, 30, 120, 900, .8); burst(bx, by, 16); if (d && j.out) d.sv += 5 }
      if (k === 'bad') feelMood('sad', 1500)
    },
    /** A device under the finger follows it, and swings back when let go. */
    grab(id, ev) {
      const d = D.get(id)
      if (!d || ev.button > 0) return
      const sx = ev.clientX, sy = ev.clientY, ox = d.x, oy = d.y
      let moved = false
      // Held long enough, it opens. A phone too busy to look at the clock meanwhile goes by when the finger came and went.
      const open = up => {
        long = 0; me.moved = true; done(); feel(1); me.hold(id)
        if (up) { quiet(); setTimeout(() => { me.moved = false }); return }
        const end = () => { removeEventListener('pointerup', end); removeEventListener('pointercancel', end); quiet(); me.moved = false }
        addEventListener('pointerup', end); addEventListener('pointercancel', end)
      }
      let long = setTimeout(() => open(), 520)
      me.moved = false
      const mv = v => {
        const dx = v.clientX - sx, dy = v.clientY - sy
        if (!moved && Math.hypot(dx, dy) < 9) return
        if (!moved) { moved = me.moved = true; clearTimeout(long); held = id; d.held = true; feel(0) }
        const w = box.clientWidth, h = box.clientHeight; d.px = hold(ox + dx, 34, w - 34); d.py = hold(oy + dy, 34, h - 60)
        if (lively()) next(true); else { d.x = d.px; d.y = d.py; raf || (raf = requestAnimationFrame(frame)) }
      }
      const done = v => { if (v && v.type === 'pointerup' && long && !moved && v.timeStamp - ev.timeStamp >= 520) { clearTimeout(long); return open(true) } clearTimeout(long); removeEventListener('pointermove', mv); removeEventListener('pointerup', done); removeEventListener('pointercancel', done); if (d.held) { d.held = false; held = null; feel(0) } if (lively()) kick(900); else raf || (raf = requestAnimationFrame(frame)) }
      addEventListener('pointermove', mv); addEventListener('pointerup', done); addEventListener('pointercancel', done)
    },
    hold() { }, moved: false,
    /** Files dragged in from outside, on a laptop. */
    hover(x, y) { hoverAt = x == null ? null : local(x, y); mark(hoverAt ? near(hoverAt[0], hoverAt[1]) : ''); kick(300) },
    under(x, y) { const p = local(x, y); return near(p[0], p[1]) },
    /** What was picked leaves the hand: dropped on a device, or thrown towards it. */
    toss(ghost, back, send) {
      let x = 0, y = 0, tilt = 0, path = null
      const put = (px, py, s, r) => { ghost.style.transform = `translate(${px.toFixed(1)}px,${py.toFixed(1)}px) translate(-50%,-50%) rotate(${r.toFixed(1)}deg) scale(${s.toFixed(3)})` }
      const f = flying = {
        live: true, at: () => local(x, y),
        end() { ghost.remove(); if (flying === f) flying = null; mark(''); kick(500) },
        to(px, py, vx) { tilt += (hold(vx * 14, -22, 22) - tilt) * .3; x = px; y = py; put(x, y, 1.08, tilt); const p = local(x, y); mark(near(p[0], p[1])); if (!raf) raf = requestAnimationFrame(frame) },
        /** vx and vy in points a millisecond. */
        let(vx, vy) {
          const [lx, ly] = local(x, y), v = Math.hypot(vx, vy)
          let id = near(lx, ly)
          if (!id && v > .45) { const l = [...D].filter(q => q[0] !== 'web'); let b = l.length === 1 ? .95 : .5; for (const [k, d] of l) { const c = ((d.x - lx) * vx + (d.y - ly) * vy) / (Math.hypot(d.x - lx, d.y - ly) * v || 1), a = Math.acos(hold(c, -1, 1)); if (a < b) { b = a; id = k } } }
          const d = D.get(id)
          if (!d) { feel(0); ghost.style.transition = 'transform .28s cubic-bezier(.2,.8,.2,1),opacity .28s'; const r = back(); if (r) put(r[0], r[1], .9, 0); ghost.style.opacity = .3; setTimeout(f.end, lively() ? 280 : 0); f.live = false; return }
          mark(id)
          if (!lively()) { f.end(); send(id); feel(1); return }
          const far = Math.hypot(d.x - lx, d.y - ly); path = { t: now(), ms: hold(far / Math.max(.9, v), 170, 420), x, y, cx: x + vx * 120, cy: y + vy * 120, id, d }; kick(900)
        },
        step(t) {
          if (!path) return
          const k = hold((t - path.t) / path.ms, 0, 1), u = 1 - k, r = box.getBoundingClientRect(), ex = path.d.x + r.left, ey = path.d.y + r.top, s = k * k * (3 - 2 * k)
          x = (1 - s) * (1 - s) * path.x + 2 * (1 - s) * s * path.cx + s * s * ex; y = (1 - s) * (1 - s) * path.y + 2 * (1 - s) * s * path.cy + s * s * ey
          put(x, y, 1.08 * u + .3 * k, tilt + k * 160)
          if (k >= 1) { const { d, id } = path; path = null; f.end(); d.sv += 7; wave(d.x, d.y, 28, 110, 700, .8); feel(1); send(id) }
        },
      }
      return f
    },
  }
  const vis = () => { last = 0; if (!document.hidden) kick(400) }
  document.addEventListener('visibilitychange', vis)
  const off = me.off; me.off = () => { document.removeEventListener('visibilitychange', vis); off() }
  return me
}

/** Follows a finger from the moment it is down: calls start once it has really moved, then move, then end with its speed. */
function track(ev, { lock, start, move, end }) {
  if (ev.button > 0) return
  const sx = ev.clientX, sy = ev.clientY, id = ev.pointerId
  let l = [[ev.timeStamp, sx, sy]], live = false
  // A slow phone hands over few points, far apart; then the last two tell the speed.
  const speed = t => { const b = l[l.length - 1]; let i = l.findIndex(p => t - p[0] < 90); if (i < 0 || i > l.length - 3) i = Math.max(0, l.length - 3); while (i < l.length - 2 && b[0] - l[i][0] > 260) i++; const a = l[i], d = Math.max(8, b[0] - a[0]); return t - b[0] > 110 ? [0, 0] : [(b[1] - a[1]) / d, (b[2] - a[2]) / d] }
  const mv = e => {
    if (e.pointerId !== id) return
    const dx = e.clientX - sx, dy = e.clientY - sy
    for (const c of e.getCoalescedEvents && e.getCoalescedEvents().length ? e.getCoalescedEvents() : [e]) l.push([c.timeStamp, c.clientX, c.clientY])
    if (l.length > 24) l = l.slice(-24)
    if (!live) { if (Math.hypot(dx, dy) < 9) return; if (lock && !lock(dx, dy)) return done(); live = true; if (start(e) === false) return done() }
    const v = speed(e.timeStamp); move(dx, dy, e, v)
  }
  // A quick flick on a slow phone can arrive as a press and a lift with nothing between them; the lift says where it went.
  const up = e => { if (e.pointerId !== id) return; if (!live && e.type === 'pointerup' && Math.hypot(e.clientX - sx, e.clientY - sy) > 24) mv(e); const z = l[l.length - 1]; if (Math.hypot(e.clientX - z[1], e.clientY - z[2]) > 2) l.push([e.timeStamp, e.clientX, e.clientY]); const v = speed(e.timeStamp); done(); if (live) { quiet(); end(e.clientX - sx, e.clientY - sy, v, e.type === 'pointercancel') } }
  const done = () => { removeEventListener('pointermove', mv); removeEventListener('pointerup', up); removeEventListener('pointercancel', up) }
  addEventListener('pointermove', mv); addEventListener('pointerup', up); addEventListener('pointercancel', up)
}
/** The click that follows a drag isn't a press. */
const quiet = () => { const f = e => { e.stopPropagation(); e.preventDefault() }; addEventListener('click', f, true); setTimeout(() => removeEventListener('click', f, true), 200) }

/** What changed since the last picture of the state, in words the owl understands. */
const seen = { jobs: null }
function changes(s) {
  const m = new Map(s.jobs.map(j => [j.id, j.state])), l = []
  if (seen.jobs) for (const j of s.jobs) {
    const a = seen.jobs.get(j.id), b = j.state
    if (a === b) continue
    if (b === 'run' && !['run', 'pause', 'lost'].includes(a)) l.push(['start', j])
    if (b === 'done' && a) l.push(['done', j])
    if (['fail', 'no'].includes(b) && a || b === 'stop' && a && j.why === 'peer') l.push(['bad', j])
  }
  seen.jobs = m
  return l
}

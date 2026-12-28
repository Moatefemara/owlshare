// What a finger can do, done with a real touch through the page's own debugger: on a pretend phone here, on Android's WebView there.
// moves({ cdp, ev, sleep, check, state, other, shot, files }) ; other() is the receiving side, files() counts what it holds.
export async function moves({ cdp, ev, sleep, check, state, other, shot, big, small, files, mouse = false, brief = false, finger }) {
  const at = async (sel, i = 0) => ev(`(()=>{const e=document.querySelectorAll(${JSON.stringify(sel)})[${i}];if(!e)return null;const r=e.getBoundingClientRect();return[r.x+r.width/2,r.y+r.height/2,r.width,r.height]})()`)
  const touch = async (from, to, ms, { stay = 0, stop = 0 } = {}) => {
    if (finger) return finger(from, to, stay || (stop ? Math.max(ms * 4, 1600) : ms))
    if (mouse) {
      const m = (type, x, y, buttons) => cdp('Input.dispatchMouseEvent', { type, x: Math.round(x), y: Math.round(y), button: 'left', buttons, clickCount: 1 }), n = Math.max(2, Math.round(ms / 16)), t0 = Date.now()
      await m('mouseMoved', from[0], from[1], 0); await m('mousePressed', from[0], from[1], 1); if (stay) await sleep(stay)
      for (let i = 1; i <= n; i++) { await m('mouseMoved', from[0] + (to[0] - from[0]) * i / n, from[1] + (to[1] - from[1]) * i / n, 1); const w = t0 + stay + ms * i / n - Date.now(); if (w > 0) await sleep(w) }
      if (stop) await sleep(stop); await m('mouseReleased', to[0], to[1], 0); return
    }
    const p = (x, y) => ({ touchPoints: [{ x: Math.round(x), y: Math.round(y), id: 1, radiusX: 4, radiusY: 4, force: 1 }] }), n = Math.max(2, Math.round(ms / 16)), t0 = Date.now(), all = []
    // Sent on time whether or not the page keeps up, as a finger does.
    all.push(cdp('Input.dispatchTouchEvent', { type: 'touchStart', ...p(...from) })); if (stay) await sleep(stay)
    for (let i = 1; i <= n; i++) { all.push(cdp('Input.dispatchTouchEvent', { type: 'touchMove', ...p(from[0] + (to[0] - from[0]) * i / n, from[1] + (to[1] - from[1]) * i / n) })); const w = t0 + stay + ms * i / n - Date.now(); if (w > 0) await sleep(w) }
    if (stop) await sleep(stop)
    all.push(cdp('Input.dispatchTouchEvent', { type: 'touchEnd', touchPoints: [] })); await Promise.all(all)
  }
  const until = async (f, ms, what) => { const t = Date.now(); for (;;) { const v = await f(); if (v) return v; if (Date.now() - t > ms) throw new Error('waited for ' + what); await sleep(120) } }
  const api = (w, a = {}) => ev(`raw(${JSON.stringify(w)},${JSON.stringify(a)}).then(r=>{if(!r.ok)throw new Error(r.why);return r.v})`)
  const outs = async () => (await state()).jobs.filter(j => j.out), one = async id => (await state()).jobs.find(j => j.id === id)
  const fresh = async what => { await ev('shut();go("home")'); await api('empty'); await api('add', { paths: [what] }); await until(async () => (await state()).basket.n === 1, 5000, 'the choice'); await sleep(900) }
  const over = async id => { const j = await one(id); if (j && ['run', 'pause', 'ask', 'scan', 'lost'].includes(j.state)) await api('stop', { id }); await sleep(400) }

  await api('set', { k: 'hintThrow', v: 9 })
  // Let go of slowly, or thrown the wrong way: nothing leaves.
  await fresh(small); let c, y, n = (await outs()).length, h = await at('.heap'), d = await at('.dev .ring')
  await touch(h, [h[0] - 40, h[1] - 60], 400, { stop: 160 }); await sleep(600); check('put back, nothing sent', (await outs()).length === n && (await state()).basket.n === 1 && !await ev('!!document.querySelector(".ghost")'))
  await touch(h, [h[0] - 20, h[1] + 80], 120); await sleep(600); check('thrown away from the device, nothing sent', (await outs()).length === n)
  // Thrown towards it.
  h = await at('.heap'); const k = touch(h, [h[0] + (d[0] - h[0]) * .42, h[1] + (d[1] - h[1]) * .42], 150); if (shot) { await sleep(110); await shot('move-1-throw') } await k
  await until(async () => (await outs()).length === n + 1, 4000, 'what was thrown'); check('thrown to the device', true); if (shot) await shot('move-2-landed')
  let j = (await outs()).sort((a, b) => b.began - a.began)[0]; await until(async () => /done|stop|no|fail/.test((await one(j.id) || { state: 'done' }).state), 60000, 'the end'); if (shot) await shot('move-3-joy'); check('it arrived', (await one(j.id)).state === 'done')
  if (!brief) {
  // Carried all the way and set down on it.
  await fresh(big); n = (await outs()).length; h = await at('.heap'); d = await at('.dev .ring')
  await touch(h, d, 500, { stop: 200 }); await until(async () => (await outs()).length === n + 1, 4000, 'what was set down'); check('set down on the device', true)
  j = (await outs()).find(x => x.state !== 'done'); await until(async () => (await one(j.id)).state === 'run' && (await one(j.id)).done > 0, 30000, 'the transfer'); await sleep(700); if (shot) await shot('move-4-flying')
  check('the picture moves, or rests to leave the phone to the transfer', await ev("document.documentElement.classList.contains('weak')") || await ev(`new Promise(f=>{const c=document.querySelector('.sky canvas'),a=c.toDataURL();setTimeout(()=>f(c.toDataURL()!==a),1400)})`))

  // A card pushed aside: a little does nothing, a lot stops it, and that can be taken back.
  await ev('go("moves")'); await sleep(500); c = await at('.swipe .over'); y = c[1] - c[3] / 2 + 26
  await touch([c[0] - 40, y], [c[0] + 30, y], 200); await sleep(500); check('a small push does nothing', (await one(j.id)).state === 'run' && !await ev('!!document.querySelector(".toast button")'))
  await touch([c[0], y], [c[0] + 12, y - 120], 250); await sleep(400); check('scrolling does nothing', (await one(j.id)).state === 'run')
  const s = touch([c[0] - 120, y], [c[0] + 130, y], 420, { stop: 120 }); if (shot) { await sleep(440); await shot('move-5-push') } await s
  await until(async () => (await one(j.id)).state === 'pause', 9000, 'the pause'); if (shot) await shot('move-6-undo'); await ev('document.querySelector(".toast button").click()'); await until(async () => (await one(j.id)).state === 'run', 5000, 'going on'); check('stopped, and taken back', true); await sleep(5600); check('it stays taken back', ['run', 'done'].includes((await one(j.id)).state))
  if ((await one(j.id)).state === 'run') { c = await at('.swipe .over'); y = c[1] - c[3] / 2 + 26; await touch([c[0] + 120, y], [c[0] - 130, y], 300, { stop: 60 }); await until(async () => (await one(j.id)).state === 'stop', 9000, 'the stop'); check('stopped for good after a few seconds', true) }
  await over(j.id); await sleep(1700)
  } else { await ev('go("moves")'); await sleep(1500) }

  // A finished one leaves the list; its files stay.
  const had = await files(), cards = await ev('document.querySelectorAll(".swipe").length')
  c = await at('.swipe .over'); y = c[1] - c[3] / 2 + 26; await touch([c[0] - 120, y], [c[0] + 130, y], 300, { stop: 60 }); await sleep(500); check('off the list', await ev('document.querySelectorAll(".swipe").length') === cards - 1)
  await ev('document.querySelector(".toast button").click()'); await sleep(400); check('back on the list', await ev('document.querySelectorAll(".swipe").length') === cards)
  c = await at('.swipe .over'); y = c[1] - c[3] / 2 + 26; await touch([c[0] - 120, y], [c[0] + 130, y], 300, { stop: 60 }); await sleep(7200); check('gone, and the files are where they were', await ev('document.querySelectorAll(".swipe").length') === cards - 1 && await files() === had)

  // The device itself: pulled it swings back, pressed long it opens.
  await api('empty'); await ev('go("home")'); await sleep(900); d = await at('.dev .ring')
  const q = touch(d, [d[0] - 90, d[1] + 70], 260, { stop: 100 }); if (shot) { await sleep(300); await shot('move-7-pull') } await q; await sleep(1300)
  const b = await at('.dev .ring'); check('swings back', Math.hypot(b[0] - d[0], b[1] - d[1]) < 12 && await ev('!document.querySelector(".sheet")'))
  await touch(d, [d[0] + 1, d[1]], 30, { stay: 750 }); let open = false; for (let i = 0; i < 15 && !open; i++) { await sleep(200); open = await ev('!!document.querySelector(".sheet")') } await sleep(300); check('a long press opens it', open)
  if (mouse) await ev('shut()'); else {
  let t = await at('.sheet header'); await touch([t[0], t[1]], [t[0], t[1] + 40], 300, { stop: 150 }); await sleep(400); check('a short pull keeps the sheet', await ev('!!document.querySelector(".sheet")'))
  t = await at('.sheet header'); await touch([t[0], t[1]], [t[0], t[1] + 200], 260); await sleep(500); check('pulled down, it closes', await ev('!document.querySelector(".sheet")'))
  }

  // With motion switched off everything still works, standing still.
  await api('set', { k: 'lively', v: false }); await fresh(small); await sleep(600)
  let calm = false; for (let i = 0; i < 4 && !calm; i++) calm = await ev(`new Promise(f=>{const p=()=>document.querySelector('.sky canvas').toDataURL()+document.querySelector('.dev').style.transform+document.querySelector('.owl').innerHTML,a=p();setTimeout(()=>f(p()===a),1200)})`) // a slow machine may still be laying the page out
  check('stands still when asked to', calm)
  n = (await outs()).length; h = await at('.heap'); d = await at('.dev .ring'); await touch(h, [h[0] + (d[0] - h[0]) * .4, h[1] + (d[1] - h[1]) * .4], 150); await until(async () => (await outs()).length === n + 1, 4000, 'what was thrown'); check('and throwing still works', true)
  await api('set', { k: 'lively', v: true }); await ev('go("home")'); await sleep(1500)
}

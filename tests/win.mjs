// The laptop's program on a real Windows, in its own window, against the phone's engine on the same machine.
import { spawn, execSync, execFileSync } from 'node:child_process'
import fs from 'node:fs'
import path from 'node:path'
import os from 'node:os'
import crypto from 'node:crypto'
import { moves } from './moves.mjs'
import { finds } from './finds.mjs'
const OUT = process.argv[2], EXE = path.resolve('build/OWLSHARE.exe'); fs.mkdirSync(OUT, { recursive: true })
const sleep = ms => new Promise(f => setTimeout(f, ms)); let bad = 0
const check = (n, v, ...m) => { if (!v) bad++; console.log(v ? 'ok  ' : 'FAIL', n, ...m) }
const until = async (f, secs, what) => { const t = Date.now(); for (;;) { let v; try { v = await f() } catch { } if (v) return v; if (Date.now() - t > secs * 1000) throw new Error('waited for ' + what); await sleep(200) } }
const ps = c => execFileSync('powershell', ['-NoProfile', '-Command', c], { encoding: 'utf8' })
const shot = n => ps(`Add-Type -A System.Windows.Forms,System.Drawing;$b=[Windows.Forms.SystemInformation]::VirtualScreen;$i=New-Object Drawing.Bitmap $b.Width,$b.Height;$g=[Drawing.Graphics]::FromImage($i);$g.CopyFromScreen($b.X,$b.Y,0,0,$i.Size);$i.Save('${path.resolve(OUT)}\\${n}.png')`)
const hash = f => crypto.createHash('sha256').update(fs.readFileSync(f)).digest('hex')
function tree(d) { const o = {}; const w = (p, r) => { for (const x of fs.readdirSync(p, { withFileTypes: true })) { const q = path.join(p, x.name), k = r + x.name; if (x.isDirectory()) { o[k + '/'] = 'dir'; w(q, k + '/') } else o[k] = hash(q) } }; w(d, ''); return o }
const same = (a, b) => JSON.stringify(Object.entries(a).sort()) === JSON.stringify(Object.entries(b).sort())
async function main() {
  const T = fs.mkdtempSync(path.join(os.tmpdir(), 'owl-')), S = path.join(T, 'مشروع الفيلا')
  for (let i = 0; i < 500; i++) { fs.mkdirSync(S + '/صور', { recursive: true }); fs.writeFileSync(`${S}/صور/صورة ${i}.jpg`, crypto.randomBytes(4000 + i)) } fs.writeFileSync(S + '/كبير.dwg', crypto.randomBytes(250e6)); fs.mkdirSync(S + '/فاضي/جوه', { recursive: true })
  const long = S + '/' + Array(9).fill('فولدر باسم طويل جدا للتجربة').join('/'); fs.mkdirSync(long, { recursive: true }); fs.writeFileSync(long + '/ملف.txt', 'x')
  const p = spawn(EXE, [], { env: { ...process.env, OWL_BROWSER_ARGS: '--remote-debugging-port=9333' }, stdio: 'inherit' })
  const f = path.join(process.env.LOCALAPPDATA, 'OWLSHARE', 'running.json'), [url, key] = await until(() => JSON.parse(fs.readFileSync(f, 'utf8')), 20, 'the program')
  const api = async (w, a = {}) => { const r = await (await fetch(url + 'api/' + w, { method: 'POST', headers: { 'x-owl': key }, body: JSON.stringify(a) })).json(); if (!r.ok) throw new Error(w + ' ' + r.why); return r.v }
  let s = await api('state'); console.log(s.me, s.nets, s.can, 'fw', s.fw)
  const page = await until(async () => (await (await fetch('http://127.0.0.1:9333/json')).json()).find(x => x.type === 'page' && x.url.startsWith(url)), 40, 'the window').catch(e => (check('its own window with its screens', false, e.message), null))
  if (page) { const ws = new WebSocket(page.webSocketDebuggerUrl); await new Promise(f => ws.onopen = f); let n = 0; const w = new Map(); ws.onmessage = e => { const m = JSON.parse(e.data); w.get(m.id)?.(m) }; const ev = x => new Promise(f => { w.set(++n, m => f(m.result?.result?.value)); ws.send(JSON.stringify({ id: n, method: 'Runtime.evaluate', params: { expression: x, returnByValue: true, awaitPromise: true } })) }); await sleep(2500); check('its own window with its screens', await until(() => ev("!!document.querySelector('.dock')"), 20, 'the screens').catch(() => false), await ev('innerWidth+"x"+innerHeight+" "+navigator.userAgent')); globalThis.ev = ev; globalThis.cdp = (method, params) => new Promise(f => { w.set(++n, f); ws.send(JSON.stringify({ id: n, method, params })) }) }
  console.log(ps(`Get-Process | Where-Object {$_.MainWindowTitle} | ForEach-Object {$_.ProcessName + ' | ' + $_.MainWindowTitle}`)); shot('win-home')
  const java = (...a) => spawn('java', ['-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dsun.jnu.encoding=UTF-8', '-cp', 'build/core;build/jvm', 'Cli', ...a], { stdio: ['pipe', 'pipe', 'inherit'] })
  const ip = s.nets[0].a, r = java('recv', path.join(T, 'ph'), 'Phone'); let ro = ''; r.stdout.on('data', d => ro += d); await sleep(1500)
  const id = await api('dial', { at: ip + ':47801' })
  if (globalThis.ev) {
    r.stdin.write('wait\n'); check('Windows sees who waits to receive', await until(() => ev("!!document.querySelector('.dev.waits')"), 8, 'the mark').catch(() => false)); await sleep(600); shot('win-waits'); r.stdin.write('nowait\n')
    await ev("document.querySelector('.ways .take').click()"); check('Windows waits to receive', await until(async () => (await api('state')).waiting && ev("!!document.querySelector('.take .qr svg')"), 8, 'the code').catch(() => false)); await sleep(900); shot('win-take')
    await ev('owl.up()'); check('and stops when closed', await until(async () => !(await api('state')).waiting, 8, 'the end').catch(() => false))
  }
  // The search, over all the drives this Windows has.
  const F = 'C:\\owl-find'; execFileSync('python', ['tests/tree.py', F, '20000'], { env: { ...process.env, SMALL: '1', PYTHONUTF8: '1' }, stdio: 'inherit' }); fs.mkdirSync(F + '\\pics'); fs.copyFileSync('docs/phone-1.png', F + '\\pics\\شاشة.png'); fs.writeFileSync(F + '\\pics\\hidden.dwg', 'x'); execSync(`attrib +h "${F}\\pics\\hidden.dwg"`)
  ps(`Add-Type -A System.Drawing;$i=[Drawing.Image]::FromFile('${F}\\pics\\شاشة.png');$i.Save('${F}\\pics\\صورة.jfif',[Drawing.Imaging.ImageFormat]::Jpeg)`)
  if (globalThis.ev) {
    await finds({ ev, api, sleep, until, check, shot: async n => { await sleep(700); shot('win-' + n) }, many: 20000, win: true })
    check('Windows keeps its own files out', (await api('find', { q: 'notepad.exe', k: 'app' })).items.every(x => !/^C:\\Windows/i.test(x.at)) && (await api('find', { q: 'hidden.dwg' })).total === 0)
    console.log('places', (await api('state')).roots); check('the folders everyone uses come first', (await api('state')).roots[0].n === 'سطح المكتب' && (await api('state')).roots.some(x => x.p === 'C:\\'))
    const small = async n => { const t = Date.now(), r = await fetch((await api('state')).pics + '/thumb?t=' + key + '&k=' + encodeURIComponent('f:' + F + '\\pics\\' + n)); return [r.status, (await r.arrayBuffer()).byteLength, Date.now() - t] }
    const a = await small('شاشة.png'), b = await small('صورة.jfif'); check('small pictures', a[0] === 200 && b[0] === 200 && a[1] < 60000, a, 'and the one Windows itself draws', b)
    await api('empty')
  }
  await api('add', { paths: [S] }); await sleep(1500); if (globalThis.ev) shot('win-ready')
  const j = (await api('send', { to: [id] }))[0]; const e = await until(async () => { const x = (await api('state')).jobs.find(x => x.id === j); return x && ['done', 'fail', 'no', 'held'].includes(x.state) && x }, 90, 'sending')
  check('Windows to phone, identical', e.state === 'done' && same(tree(S), tree(path.join(T, 'ph', 'OWLSHARE', 'مشروع الفيلا'))), e.state, e.why, (e.bytes / (e.ended - e.began) / 1000).toFixed(0) + ' MB/s on one machine')
  r.kill(); await sleep(800); await api('trust', { id, on: true }).catch(() => { })
  const back = java('send', path.join(T, 'ph'), 'Phone', ip + ':47800', path.join(T, 'ph', 'OWLSHARE')); let bo = ''; back.stdout.on('data', d => bo += d)
  const q = await until(async () => (await api('state')).jobs.find(x => !x.out && (x.state !== 'scan')), 30, 'the offer').catch(x => { console.log(bo); throw x }); if (q.state === 'ask') { await until(async () => (await api('state')).jobs.find(x => x.id === q.id).listed, 20, 'the list'); await sleep(600); shot('win-offer'); await api('yes', { id: q.id }) }
  const g = await until(async () => { const x = (await api('state')).jobs.find(x => x.id === q.id); return x && ['done', 'fail', 'held'].includes(x.state) && x }, 90, 'receiving'); check('phone to Windows, identical', g.state === 'done' && same(tree(S), tree(path.join(g.places[0], 'مشروع الفيلا'))), g.state, g.why, g.places, bo.split('\n').filter(x => /^OK/.test(x)).join())
  await sleep(700); shot('win-arrived')
  // The parts that belong to Windows itself.
  for (const [w, a, look] of [['shell', { on: true }, x => x.shell], ['autorun', { on: true }, x => x.autorun], ['autorun', { on: false }, x => !x.autorun], ['shell', { on: false }, x => !x.shell], ['firewall', {}, x => x.fw]]) try { await api(w, a); check('Windows: ' + w + ' ' + JSON.stringify(a), await until(async () => look(await api('state')), 15, w)) } catch (e) { check('Windows: ' + w, false, e.message) }
  await api('direct', { on: true }); const d = await until(async () => { const d = (await api('state')).direct; return d.state !== 'start' && d.state !== 'off' && d }, 60, 'an answer about the hotspot').catch(e => ({ state: e.message })); check('hotspot stands or says why not', d.state === 'on' || d.state === 'fail' && d.why, JSON.stringify(d))
  // What a mouse can do in its window: throwing, and pushing a card aside.
  if (globalThis.cdp) {
    const r2 = java('recv', path.join(T, 'ph'), 'Phone'); await sleep(1500); await api('dial', { at: ip + ':47801' }).catch(e => console.log('dial', e.message)); await sleep(1500); check('stands still when Windows asks for less motion', !await ev("matchMedia('(prefers-reduced-motion: reduce)').matches && lively()")); await cdp('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-reduced-motion', value: 'no-preference' }] }); await sleep(300); await api('set', { k: 'lively', v: true }); fs.mkdirSync(T + '/small'); for (let i = 0; i < 6; i++) fs.writeFileSync(`${T}/small/${i}.dwg`, crypto.randomBytes(2e6))
    const count = d => fs.existsSync(d) ? fs.readdirSync(d, { recursive: true }).length : 0
    check('motion is on', await ev('lively()')); await moves({ cdp, ev, sleep, check, mouse: true, brief: true, state: () => api('state'), shot: async n => shot('win-' + n), small: T + '/small', files: () => count(T + '/ph/OWLSHARE') + count(path.join(os.homedir(), 'Downloads', 'OWLSHARE')) }).catch(e => { check('moves by mouse', false, e.message); shot('win-moves-stopped') }); r2.kill()
  }
  // Opened a second time with a file, as the right-click menu does: the first one takes it.
  await api('empty'); execSync(`"${EXE}" "${S}\\كبير.dwg"`); await sleep(1500); check('a second opening hands its file to the first', (await api('state')).basket.n === 1); shot('win-again')
  p.kill()
}
main().catch(e => { bad++; console.log('STOPPED', e.stack); try { shot('win-stopped') } catch { } }).then(() => { console.log(bad ? 'BAD ' + bad : 'ALL GOOD'); process.exit(bad ? 1 : 0) })

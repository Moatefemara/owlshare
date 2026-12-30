// What the emulator tests share: a phone driven through adb and its page, the laptop's program, and a few helpers.
import { execFileSync, spawn, execSync } from 'node:child_process'
import fs from 'node:fs'
import path from 'node:path'
import crypto from 'node:crypto'
export const PKG = 'com.owlshare.app'
export const sleep = ms => new Promise(f => setTimeout(f, ms))
let bad = 0
export const tally = () => bad
export const check = (n, v, ...m) => { if (!v) bad++; console.log(v ? 'ok  ' : 'FAIL', n, ...m) }
export const until = async (f, secs, what) => { const t = Date.now(); for (;;) { let v; try { v = await f() } catch { } if (v) return v; if (Date.now() - t > secs * 1000) throw new Error('waited for ' + what); await sleep(200) } }

export class Phone {
  constructor(serial, port, view, out) { this.out = out; this.s = serial; this.port = port; this.view = view; this.n = 0 }
  adb(...a) { return execFileSync('adb', ['-s', this.s, ...a], { encoding: 'utf8', timeout: 180000, maxBuffer: 1 << 28, stdio: ['ignore', 'pipe', 'pipe'] }) }
  sh(c) { return this.adb('shell', c) }
  sdk() { return this._sdk ??= +this.sh('getprop ro.build.version.sdk') }
  start() { this.sh(`am start -W -n ${PKG}/.Main`) }
  /** Joins the page. On a new emulator Google's services update themselves, and Android then ends whoever uses them: not this app's doing, so it is opened again. Anything else counts. */
  async look() {
    // The line to the emulator may drop for a moment.
    const t = await until(() => this.sh("date '+%m-%d %H:%M:%S.000'").trim(), 20, 'the line to the phone')
    try { await this.join() } catch (e) {
      const l = this.adb('logcat', '-d', '-b', 'main,system,crash,events', '-t', t).split('\n').filter(l => l.includes(PKG) && /am_kill|am_proc_died|am_crash|am_anr|FATAL|Killing/.test(l) || /FATAL EXCEPTION/.test(l)); console.log('gone?', e.message, l.join('\n').slice(0, 1500))
      if (!l.some(x => /depends on provider/.test(x)) || l.some(x => /am_crash|am_anr|FATAL/.test(x))) throw e
      this.start(); await this.join()
    }
  }
  async join() {
    const pid = await until(() => this.sh('pidof ' + PKG).trim(), 20, 'process')
    await until(() => this.sh('cat /proc/net/unix').includes('webview_devtools_remote_' + pid), 40, 'pages')
    this.adb('forward', 'tcp:' + this.view, 'localabstract:webview_devtools_remote_' + pid)
    const p = await until(async () => (await (await fetch(`http://127.0.0.1:${this.view}/json`)).json()).find(x => x.url.includes('owl.local')), 40, 'page')
    // Joined too early, while the page is still being put in place, an old WebView never answers, though the app is open and well: join again.
    for (let i = 0; ; i++) {
      this.ws = new WebSocket(p.webSocketDebuggerUrl); this.wait = new Map()
      this.ws.onmessage = e => { const m = JSON.parse(e.data); if (m.id && this.wait.has(m.id)) { this.wait.get(m.id)(m); this.wait.delete(m.id) } else if (m.method === 'Runtime.exceptionThrown') { bad++; console.log('PAGE ERROR', JSON.stringify(m.params).slice(0, 500)) } }
      await new Promise((a, b) => { this.ws.onopen = a; this.ws.onerror = b })
      const on = await Promise.race([this.cdp('Runtime.enable').then(() => true, () => false), sleep(8000).then(() => false)])
      if (on || i > 3) break
      console.log('joined too early, again'); this.ws.close(); await sleep(500)
    }
    await until(() => this.ev('!!S'), 40, 'first picture')
  }
  /** Whether the app keeps the screen on. Looking at a page keeps it on as well, so nobody looks meanwhile. */
  async keepsOn(want, meanwhile) {
    this.ws.close(); const t = Date.now(), on = () => /SCREEN_BRIGHT_WAKE_LOCK[^\n]*WindowManager/.test(this.sh('dumpsys power')); await sleep(1500); if (meanwhile) await meanwhile()
    const v = await until(() => on() === want, 30, 'the screen').then(() => want, () => !want)
    console.log(v ? 'screen kept on' : 'screen free to sleep', 'after', ((Date.now() - t) / 1000).toFixed(1), 's')
    if (v !== want) console.log(this.sh('dumpsys power').split('\n').filter(l => /SCREEN_BRIGHT/.test(l)).join('\n'), this.sh('dumpsys window').split('\n').filter(l => /Window #|KEEP_SCREEN|mHoldScreen|mCurrentFocus/i.test(l)).join('\n'))
    await this.look(); return v
  }
  cdp(method, params = {}) { return new Promise((f, no) => { const id = ++this.n, t = setTimeout(() => no(new Error('the page did not answer: ' + JSON.stringify(params).slice(0, 160))), 45000); this.wait.set(id, x => { clearTimeout(t); f(x) }); this.ws.send(JSON.stringify({ id, method, params })) }) }
  async ev(x) { const r = await this.cdp('Runtime.evaluate', { expression: x, awaitPromise: true, returnByValue: true }); if (r.result.exceptionDetails) throw new Error(JSON.stringify(r.result.exceptionDetails).slice(0, 400)); return r.result.result.value }
  async api(w, a = {}) { const r = await this.ev(`raw(${JSON.stringify(w)},${JSON.stringify(a)})`); if (!r.ok) throw new Error(w + ' ' + r.why); return r.v }
  state() { return this.ev('S') }
  tap(sel, i = 0) { return this.ev(`(()=>{const e=[...document.querySelectorAll(${JSON.stringify(sel)})][${i}];if(!e)throw new Error('no '+${JSON.stringify(sel)});e.click()})()`) }
  tapText(t) { return this.ev(`(()=>{const e=[...document.querySelectorAll('button')].filter(x=>x.innerText.includes(${JSON.stringify(t)})).pop();if(!e)throw new Error('no '+${JSON.stringify(t)});e.click()})()`) }
  async shot(n) { await sleep(700); fs.writeFileSync(path.join(this.out, n + '.png'), execFileSync('adb', ['-s', this.s, 'exec-out', 'screencap', '-p'], { maxBuffer: 1 << 28 })) }
  /** Presses something on the screen itself, whoever owns it. */
  async press(text, secs = 15) {
    const [, x] = await until(() => { this.sh('uiautomator dump /sdcard/w.xml >/dev/null 2>&1'); const m = this.sh('cat /sdcard/w.xml').match(new RegExp(`(?:text|content-desc)="${text}"[^>]*?bounds="([^"]+)"`, 'i')); return m && [0, m[1]] }, secs, text)
    const [a, b, c, d] = x.match(/\d+/g).map(Number); this.sh(`input tap ${(a + c) >> 1} ${(b + d) >> 1}`)
  }
}

export class Laptop {
  constructor(dir, name) { this.dir = dir; this.name = name }
  async start() {
    fs.mkdirSync(this.dir, { recursive: true })
    this.p = spawn('build/owlshare-linux', [], { env: { ...process.env, OWL_HOME: this.dir, OWL_NAME: this.name, OWL_WINDOWS: '1' }, stdio: ['ignore', 'pipe', 'inherit'] })
    let o = ''; this.p.stdout.on('data', d => o += d)
    const m = await until(() => o.match(/SCREEN (\S+)#k=(\w+)/), 15, 'laptop'); this.url = m[1]; this.key = m[2]
  }
  async api(w, a = {}) { const r = await (await fetch(this.url + 'api/' + w, { method: 'POST', headers: { 'x-owl': this.key }, body: JSON.stringify(a) })).json(); if (!r.ok) throw new Error(w + ' ' + r.why); return r.v }
  state() { return this.api('state') }
}

export const job = async (who, f) => (await who.state()).jobs.find(f)
export const settled = (who, id, secs) => until(async () => { const j = await job(who, x => x.id === id); return j && ['done', 'fail', 'no', 'stop', 'held'].includes(j.state) && j }, secs, 'the end of a transfer')
export const hash = f => crypto.createHash('sha256').update(fs.readFileSync(f)).digest('hex')
export function tree(d) { const o = {}; const w = (p, r) => { for (const x of fs.readdirSync(p, { withFileTypes: true })) { const q = path.join(p, x.name), k = r + x.name; if (x.isDirectory()) { o[k + '/'] = 'dir'; w(q, k + '/') } else o[k] = hash(q) } }; w(d, ''); return o }
export function droidTree(ph, d) {
  const o = {}, q = `'${d}'`
  for (const l of ph.sh(`cd ${q} && find . -mindepth 1 -type d`).split('\n')) if (l.trim()) o[l.trim().slice(2) + '/'] = 'dir'
  for (const l of ph.sh(`cd ${q} && find . -type f -print0 | xargs -0 sha256sum`).split('\n')) { const m = l.match(/^\\?(\w{64}) [ *]\.\/(.*)$/); if (m) o[m[2]] = m[1] }
  return o
}
export const same = (a, b) => { const x = Object.keys(a), y = Object.keys(b); return x.length === y.length && x.every(k => a[k] === b[k]) }
export const diff = (a, b) => [...new Set([...Object.keys(a), ...Object.keys(b)])].filter(k => a[k] !== b[k]).slice(0, 6)
export const blob = (p, n) => { fs.mkdirSync(path.dirname(p), { recursive: true }); fs.writeFileSync(p, crypto.randomBytes(n)) }

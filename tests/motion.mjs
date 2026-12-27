// The motion on a real Android: every gesture, films of them, and what they cost next to the version before.
// node tests/motion.mjs NEW.apk OLD.apk OUT
import { execSync, spawn, execFileSync } from 'node:child_process'
import fs from 'node:fs'
import { Phone, Laptop, check, tally, sleep, until, blob, settled, PKG } from './phone-kit.mjs'
import { moves } from './moves.mjs'
const [, , NEW, OLD, OUT] = process.argv; fs.mkdirSync(OUT, { recursive: true })
const T = fs.mkdtempSync('/tmp/owlm-'), save = '/sdcard/Download/OWLSHARE'
async function main() {
  const ph = new Phone(execSync('adb devices').toString().match(/^(emulator-\d+)\s+device/m)[1], 47800, 9222, OUT), sdk = ph.sdk()
  console.log('android', sdk); ph.sh('settings put global owlshare_look 1; settings put global hide_error_dialogs 1; settings put system screen_off_timeout 1800000; svc power stayon true; wm dismiss-keyguard; settings put global device_name "موبايل محمد"')
  for (const k of ['animator_duration_scale', 'transition_animation_scale', 'window_animation_scale']) ph.sh(`settings put global ${k} 1`)
  const lap = new Laptop(T + '/lap', 'لاب المكتب'); await lap.start(); let id, me
  const put = async apk => {
    try { ph.adb('uninstall', PKG) } catch { } ph.adb('install', apk); if (sdk > 32) ph.sh(`pm grant ${PKG} android.permission.POST_NOTIFICATIONS`); if (sdk >= 30) ph.sh(`appops set --uid ${PKG} MANAGE_EXTERNAL_STORAGE allow`); else ph.sh(`pm grant ${PKG} android.permission.WRITE_EXTERNAL_STORAGE; pm grant ${PKG} android.permission.READ_EXTERNAL_STORAGE`)
    ph.start(); await ph.look(); await until(async () => (await ph.state()).nets.length, 60, 'the network'); await ph.api('look', { on: true })
    for (let i = 0; ; i++) try { id = await ph.api('dial', { at: '10.0.2.2:47800' }); break } catch (e) { if (i > 4) throw e; await sleep(2000) }
    await ph.api('trust', { id, on: true }); me = await until(async () => (await lap.state()).peers.find(p => p.on), 15, 'the phone'); await lap.api('trust', { id: me.id, on: true }); await sleep(1200)
  }
  const film = name => { const p = spawn('adb', ['-s', ph.s, 'shell', 'screenrecord', '--bit-rate', '12000000', '--size', sdk > 30 ? '540x1200' : '720x1600', '--time-limit', '175', `/sdcard/${name}.mp4`], { stdio: 'ignore' }); return async () => { ph.sh('pkill -2 screenrecord || true'); await sleep(2500); p.kill(); try { ph.adb('pull', `/sdcard/${name}.mp4`, `${OUT}/${name}.mp4`) } catch (e) { console.log('no film', e.message) } } }

  // Which is faster? Taken in turns on the same machine, with the screen on and the picture showing.
  blob(T + '/sample.rvt', 120e6); const got = { old: { to: [], from: [] }, new: { to: [], from: [] } }, sum = async (j, ms = 200) => { const x = await settled(lap, j, ms); if (x.state !== 'done') throw new Error('speed run ' + x.state + ' ' + x.why); return x.bytes / (x.ended - x.began) / 1000 }
  for (const v of process.env.QUICK ? [] : ['old', 'new', 'new', 'old', 'old', 'new', 'new', 'old']) {
    await put(v === 'new' ? NEW : OLD); const s = await ph.state(), dir = s.me.save; if (v === 'new') check('motion is on', !s.calm && await ph.ev('lively()'))
    await lap.api('empty'); await lap.api('add', { paths: [T + '/sample.rvt'] }); await sleep(500); got[v].to.push(await sum((await lap.api('send', { to: [me.id] }))[0]))
    await ph.api('empty'); await ph.api('add', { paths: [dir + '/sample.rvt'] }); await sleep(500); got[v].from.push(await sum((await ph.api('send', { to: [id] }))[0]))
    ph.sh(`rm -r '${dir}'`); fs.rmSync(T + '/lap/OWLSHARE', { recursive: true, force: true }); console.log(v, 'to phone', got[v].to.at(-1).toFixed(1), 'from phone', got[v].from.at(-1).toFixed(1), 'MB/s')
  }
  const mid = a => { a = [...a].sort((x, y) => x - y); return (a[1] + a[2]) / 2 }, mean = a => a.reduce((x, y) => x + y) / a.length
  if (!process.env.QUICK) for (const w of ['to', 'from']) { const a = mean(got.old[w]), b = mean(got.new[w]); console.log(`SPEED android ${sdk}, ${w} phone: before ${a.toFixed(1)} (middle ${mid(got.old[w]).toFixed(1)}), after ${b.toFixed(1)} (middle ${mid(got.new[w]).toFixed(1)}) MB/s, ${((b / a - 1) * 100).toFixed(0)}%`) }

  // Every gesture, by touch. The two older phones here draw six pictures a second, as a very weak phone would; the newer two get a smaller screen, which this machine can draw smoothly.
  if (sdk > 30) ph.sh('wm size 540x1200; wm density 210')
  await put(NEW); const dir = (await ph.state()).me.save, here = '/sdcard/OwlTest'; ph.sh(`rm -r ${here}; mkdir -p ${here}/small; dd if=/dev/zero of=${here}/big.bin bs=1048576 count=1500 2>/dev/null; for i in 1 2 3 4 5; do dd if=/dev/urandom of=${here}/small/$i.dwg bs=100000 count=9 2>/dev/null; done; true`)
  const count = d => fs.existsSync(d) ? fs.readdirSync(d, { recursive: true }).length : 0; ph.sh(`dumpsys gfxinfo ${PKG} reset > /dev/null`)
  await ph.ev(`window.L=[];for(const k of ['pointerdown','pointermove','pointerup','pointercancel','touchstart','touchend','touchcancel'])addEventListener(k,e=>{L.push([k,Math.round(e.timeStamp),e.target.className||e.target.tagName,Math.round(e.clientX||0),Math.round(e.clientY||0)].join(' '));L=L.slice(-60)},true)`); const heard = async () => console.log('what the page felt', await ph.ev('[innerWidth,innerHeight,devicePixelRatio,document.hidden].join()+"\\n"+L.join("\\n")'), JSON.stringify(ph.errs))
  const stop = film('motion'); await sleep(1000)
  await moves({ cdp: async (m, a) => { const r = await ph.cdp(m, a); if (r.error) (ph.errs = ph.errs || []).push(m + ' ' + r.error.message); return r }, ev: x => ph.ev(x), sleep, check, state: () => ph.state(), shot: async n => fs.writeFileSync(`${OUT}/${n}.png`, execFileSync('adb', ['-s', ph.s, 'exec-out', 'screencap', '-p'], { maxBuffer: 1 << 28 })), big: here + '/big.bin', small: here + '/small', files: () => count(T + '/lap/OWLSHARE') + ph.sh(`find ${here} '${dir}' -type f 2>/dev/null | wc -l; true`).trim() }).catch(async e => { check('all the gestures', false, e.message); await heard() })
  await stop(); console.log(ph.sh(`dumpsys gfxinfo ${PKG}`).split('\n').filter(l => /Total frames|Janky frames:|percentile/.test(l)).slice(0, 6).join(' | '))

  console.log('pictures a second', await ph.ev(`new Promise(f=>{let n=0;const t=performance.now(),q=()=>{n++;performance.now()-t<2000?requestAnimationFrame(q):f((n/2).toFixed(0))};q()})`))
  // One throw the way a finger does it, through Android itself; then told to stand still by the phone's own setting.
  await ph.api('empty'); await ph.api('add', { paths: [here + '/small'] }); await sleep(1500)
  const g = await ph.ev(`(()=>{const c=s=>{const r=document.querySelector(s).getBoundingClientRect();return[(r.x+r.width/2)*devicePixelRatio,(r.y+r.height/2)*devicePixelRatio]};return[c('.heap'),c('.dev .ring')]})()`), n = (await ph.state()).jobs.length
  ph.sh('uiautomator dump /sdcard/w.xml >/dev/null 2>&1; true'); const m = ph.sh('cat /sdcard/w.xml').match(/class="android.webkit.WebView"[^>]*?bounds="\[(\d+),(\d+)\]/), [ox, oy] = m ? [+m[1], +m[2]] : [0, 0]; const h = g[0], d = g[1]
  ph.sh(`input swipe ${[h[0] + ox, h[1] + oy, h[0] + (d[0] - h[0]) * .45 + ox, h[1] + (d[1] - h[1]) * .45 + oy].map(Math.round).join(' ')} 160`); { const went = await until(async () => (await ph.state()).jobs.length === n + 1, 8, 'the throw').catch(() => false); check('thrown by a finger of Android itself', went); if (!went) { console.log('aimed at', g, ox, oy); await heard() } } await sleep(2500)
  ph.sh('settings put global animator_duration_scale 0; input keyevent HOME'); await sleep(800); ph.start(); await sleep(1500); check('stands still when the phone asks for less motion', await until(async () => (await ph.state()).calm && !await ph.ev('lively()'), 8, 'the calm').catch(() => false))
  const log = ph.adb('logcat', '-d'); check('no crash', !/FATAL EXCEPTION[\s\S]{0,300}com\.owlshare/.test(log)); lap.p.kill()
}
main().catch(e => check('STOPPED', false, e.message)).then(() => { console.log(tally() ? `BAD ${tally()}` : 'ALL GOOD'); process.exit(tally() ? 1 : 0) })

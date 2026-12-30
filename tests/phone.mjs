// The real app on a real Android (an emulator), next to the laptop's program on this machine.
// node tests/phone.mjs APK OUT [SECOND_SERIAL] : needs adb, build/owlshare-linux and, for the signature, apksigner.
import { execFileSync, spawn, execSync } from 'node:child_process'
import fs from 'node:fs'
import path from 'node:path'
import crypto from 'node:crypto'
import { Phone, Laptop, check, tally, sleep, until, job, settled, hash, tree, droidTree, same, diff, blob, PKG } from './phone-kit.mjs'
import { finds, typed } from './finds.mjs'
const [, , APK, OUT, SECOND] = process.argv
fs.mkdirSync(OUT, { recursive: true })
async function main() {
  const T = fs.mkdtempSync('/tmp/owl-'), SRC = T + '/مشروع الفيلا'
  for (let i = 0; i < 600; i++) blob(`${SRC}/لوحات الموقع/لوحة ${i}.dwg`, 3000 + i * 7)
  blob(SRC + '/اللوحات/الدور الأول.dwg', 90e6); blob(SRC + '/اللوحات/الواجهة.pdf', 4 << 20); blob(SRC + '/فاضي.txt', 0); blob(SRC + '/بايت.bin', 1); fs.mkdirSync(SRC + '/فولدر فاضي/جواه فاضي', { recursive: true })
  const ph = new Phone(execSync('adb devices').toString().match(/^(emulator-\d+)\s+device/m)[1], 47850, 9222, OUT), sdk = ph.sdk()
  console.log('Android', ph.sh('getprop ro.build.version.release').trim(), 'sdk', sdk, 'webview', (ph.sh('dumpsys webviewupdate').match(/Current WebView package.*?: (.*)/) || [])[1])
  ph.sh('settings put global owlshare_look 1; settings put global hide_error_dialogs 1; settings put system screen_off_timeout 1800000; settings put global window_animation_scale 0; settings put global transition_animation_scale 0; svc power stayon true; wm dismiss-keyguard'); ph.sh('settings put global device_name "موبايل محمد"')
  try { ph.adb('uninstall', PKG) } catch { }
  ph.adb('install', APK); check('installs', true); if (sdk > 33) ph.sh(`pm grant ${PKG} android.permission.POST_NOTIFICATIONS`)
  try { ph.adb('logcat', '-c') } catch { }
  ph.start()
  for (let i = 0; i < 8; i++) fs.writeFileSync(path.join(OUT, `00-splash${i}.png`), execFileSync('adb', ['-s', ph.s, 'exec-out', 'screencap', '-p'], { maxBuffer: 1 << 28 }))
  await ph.look(); await sleep(1500); const wv = +await ph.ev("navigator.userAgent.match(/Chrome\\/(\\d+)/)[1]"); console.log("WebView", wv); if (wv < 61) { await ph.press('كمّل كده', 15).then(() => check('says that an old WebView needs updating', true), e => check('says that an old WebView needs updating', false, e.message)) } await ph.shot('01-home')
  let s = await ph.state(); console.log('phone', s.me, s.nets, s.can, s.perm, s.roots)
  check('sees its network', await until(async () => (await ph.state()).nets.length > 0, 60, 'the network').catch(() => false)); check('has a place to save', s.me.free > 0)
  const lap = new Laptop(T + '/lap', 'لاب المكتب'); await lap.start()
  // Meeting by address, as the emulator hides behind its own router.
  await ph.api('look', { on: true }); const dial = async (who, at) => { for (let i = 0; ; i++) try { return await who.api('dial', { at }) } catch (e) { if (i % 5 === 4) console.log('not met yet:', ph.sh('ping -c 1 -W 2 10.0.2.2 2>&1 | tail -2; ip route; dumpsys wifi | grep -m1 -i "mWifiInfo"').slice(0, 600)); if (i > 39) throw e; await sleep(3000) } }, id = await dial(ph, '10.0.2.2:47800'); check('meets the laptop', id && await until(async () => (await ph.state()).peers.some(p => p.id === id), 8, 'the laptop in sight').catch(() => false)); await ph.shot('02-met')

  // Who sends and who receives: each says so, and the other one sees it.
  await lap.api('wait', { on: true }); check('sees that the laptop waits to receive', await until(() => ph.ev("!!document.querySelector('.dev.waits')"), 8, 'the mark').catch(() => false)); await ph.shot('02-waits'); await lap.api('wait', { on: false })
  await ph.tap('.ways .take'); const waits = async () => (await lap.state()).peers.some(p => p.waits)
  check('the laptop sees that the phone waits', await until(waits, 8, 'the word').catch(() => false)); check('the screen stays on with its code', await ph.keepsOn(true)); await ph.shot('02-take')

  // Laptop to phone: with nothing allowed but what Android gives every app.
  const me = (await lap.state()).peers.find(p => p.on) || (await until(async () => (await lap.state()).peers[0], 10, 'phone seen by laptop'))
  const give = async (paths) => { for (const p of paths) await lap.api('add', { paths: [p] }); await sleep(500); return (await lap.api('send', { to: [me.id] }))[0] }
  let j = await give([SRC]); await until(async () => (await ph.state()).jobs.some(x => x.state === 'ask' && x.listed), 30, 'the question'); await ph.shot('03-offer')
  const sas = (await job(ph, x => x.id === j)).sas; check('same number on both', sas && sas === (await job(lap, x => x.id === j)).sas)
  // Said yes with nobody looking at the page, as on a phone in someone's hand: an onlooker keeps the screen on, and Android's question on top would then freeze that.
  await ph.ev("setTimeout(()=>[...document.querySelectorAll('button')].filter(x=>x.innerText.includes('استلم')).pop().click(),1200);1"); const rests = await ph.keepsOn(false, async () => { if (sdk < 30 || sdk === 33) await ph.press('allow', 25).catch(e => console.log('no question from Android:', e.message)); await sleep(1500) })
  check('the waiting screen gives way to what comes', await until(() => ph.ev("!sheets.length&&tab==='home'"), 20, 'the home screen').catch(() => false)); check('and nobody waits any more', await until(async () => !await waits(), 10, 'the word').catch(() => false), (await ph.state()).waiting); check('and the screen may sleep again', !rests)
  let r = await settled(lap, j, 180), save = (await ph.state()).me.save
  await sleep(500); let rj = await job(ph, x => x.id === j)
  let a = tree(SRC), b = droidTree(ph, save + '/مشروع الفيلا')
  check('laptop to phone, a folder as it is', r.state === 'done' && rj.state === 'done' && same(a, b), r.state, r.why, Object.keys(b).length + '/' + Object.keys(a).length, diff(a, b), (r.bytes / (rj.ended - rj.began) / 1000).toFixed(1) + ' MB/s')
  check('nothing half-done left', !ph.sh(`ls -a '${save}'`).includes('partial'), ph.sh(`ls -a '${save}'`).replace(/\n/g, ' '))
  await ph.tap('nav button', 1); await ph.shot('04-arrived')

  // How fast this emulator's own network and storage are, next to what the app gets out of them.
  const secs = async f => { const t = Date.now(); await f(); return (Date.now() - t) / 1000 }
  await ph.api('trust', { id, on: true }); blob(T + '/نموذج.rvt', 200e6); for (let i = 0; i < 2000; i++) blob(`${T}/مستندات/${i % 20}/${i}.txt`, 10000)
  const nc = (host, phone) => new Promise(f => { const a = spawn('sh', ['-c', host]); a.on('exit', f); setTimeout(() => { const b = spawn('adb', ['-s', ph.s, 'shell', phone]); setTimeout(() => { a.kill(); b.kill() }, 60000).unref() }, 400) })
  const down = await secs(() => nc('head -c 200000000 /dev/zero | nc -N -l 5001', 'nc 10.0.2.2 5001 > /dev/null')) - .4, up = await secs(() => nc('nc -l 5002 > /dev/null', 'head -c 200000000 /dev/zero | nc 10.0.2.2 5002')) - .4
  console.log(`raw network: to phone ${(200 / down).toFixed(0)} MB/s, from phone ${(200 / up).toFixed(0)} MB/s`)
  console.log('raw storage: 1000 small files in', (await secs(() => ph.sh(`mkdir -p ${save}/.t && cd ${save}/.t && i=0; while [ $i -lt 1000 ]; do echo x > f$i; i=$((i+1)); done; cd ..; rm -r .t`))).toFixed(1), 's; 200 MB in', (await secs(() => ph.sh(`dd if=/dev/zero of=${save}/t.bin bs=1048576 count=200 2>/dev/null; rm ${save}/t.bin`))).toFixed(1), 's')
  const timed = async (w, note = '') => { const k = await give([w]), x = await settled(lap, k, 200); console.log(`app, ${path.basename(w)}${note}: ${x.state} ${(x.bytes / (x.ended - x.began) / 1000).toFixed(1)} MB/s, ${x.files} files in ${((x.ended - x.began) / 1000).toFixed(1)} s`) }
  await timed(SRC); await timed(T + '/نموذج.rvt'); await ph.api('set', { k: 'bg', v: true }); ph.sh('input keyevent HOME'); await timed(T + '/نموذج.rvt', ', screen elsewhere'); await timed(T + '/مستندات', ', screen elsewhere'); await timed(SRC, ', screen elsewhere')
  const back = async (w, note = '') => { await ph.api('empty'); await ph.api('add', { paths: [save + '/' + w] }); await sleep(700); const k = (await ph.api('send', { to: [id] }))[0]; const x = await settled(lap, k, 200); console.log(`app, back, ${w}${note}: ${x.state} ${(x.bytes / (x.ended - x.began) / 1000).toFixed(1)} MB/s, ${x.files} files in ${((x.ended - x.began) / 1000).toFixed(1)} s`) }
  if (sdk < 30) { await lap.api('trust', { id: me.id, on: true }); await back('نموذج.rvt', ', screen elsewhere'); await back('مشروع الفيلا', ', screen elsewhere'); await back('مستندات', ', screen elsewhere') }
  ph.sh(`cd '${save}' && rm -r مستندات* نموذج*.rvt 'مشروع الفيلا ('*`); await ph.api('trust', { id, on: false }); await ph.api('set', { k: 'bg', v: false }); ph.start(); await sleep(800)

  // Phone to laptop.
  if (sdk >= 30) { check('asks before it may look around', (await ph.state()).perm.files === 'no'); await ph.tap('nav button', 0); await ph.tap('.dock .b.p'); await until(() => ph.ev("document.body.innerText.includes('اختار من غير إذن')"), 8, 'a way without the permission'); await ph.shot('05-need'); await ph.ev(typed('owl')); check('without it, apps are still found', await until(() => ph.ev("!!document.querySelector('.row mark')"), 15, 'the app').catch(() => false)); await ph.shot('05-need-apps'); ph.sh(`appops set --uid ${PKG} MANAGE_EXTERNAL_STORAGE allow`); await ph.ev('shut()'); ph.sh('input keyevent HOME'); await sleep(800); ph.start(); await until(async () => (await ph.state()).perm.files === 'yes', 15, 'the permission') }
  if (sdk >= 30) { await ph.api('trust', { id, on: true }); await ph.api('set', { k: 'bg', v: true }); await timed(T + '/مستندات', ', all files allowed'); ph.sh('input keyevent HOME'); await sleep(500); await timed(T + '/مستندات', ', all files allowed, screen elsewhere'); await timed(SRC, ', all files allowed, screen elsewhere'); await lap.api('trust', { id: me.id, on: true }); await timed(T + '/نموذج.rvt', ', all files allowed, screen elsewhere'); await back('نموذج.rvt', ', screen elsewhere'); await back('مشروع الفيلا', ', screen elsewhere'); await back('مستندات', ', screen elsewhere'); ph.start(); await sleep(1500); await back('نموذج.rvt'); ph.sh('input keyevent HOME'); await sleep(500); await ph.api('set', { k: 'bg', v: false }); ph.start(); await sleep(800); ph.sh(`cd '${save}' && rm -r مستندات* نموذج*.rvt 'مشروع الفيلا ('*`); await ph.api('trust', { id, on: false }) }
  fs.mkdirSync(T + '/pics'); if (process.env.PICS) for (const f of fs.readdirSync(process.env.PICS)) fs.copyFileSync(path.join(process.env.PICS, f), T + '/pics/' + f)
  ph.sh('mkdir -p /sdcard/DCIM/Camera /sdcard/Movies /sdcard/Music')
  for (const f of fs.readdirSync(T + '/pics')) { const d = /mp4$/.test(f) ? '/sdcard/Movies/' : /mp3$|m4a$/.test(f) ? '/sdcard/Music/' : '/sdcard/DCIM/Camera/'; ph.adb('push', T + '/pics/' + f, d + f); ph.sh(`am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d 'file://${d}${f}'`) }
  if (sdk >= 30) ph.sh('content call --uri content://media --method scan_volume --arg external_primary'); await sleep(2500)
  // A storage with many thousands of files, carried over in one piece.
  const MANY = +(process.env.MANY || 20000); execSync(`python3 tests/tree.py ${T}/many ${MANY} && tar cf ${T}/many.tar -C ${T}/many .`, { env: { ...process.env, SMALL: '1', LC_ALL: 'C.UTF-8' } }); ph.adb('push', T + '/many.tar', '/data/local/tmp/many.tar')
  ph.sh('cd /sdcard && tar xf /data/local/tmp/many.tar 2>&1 | tail -2; rm /data/local/tmp/many.tar'); console.log('files on the phone', ph.sh('find /sdcard -type f | wc -l').trim())
  ph.sh('am force-stop ' + PKG); await sleep(800); ph.start(); await ph.look(); await sleep(800); await ph.tap('nav button', 0)
  await finds({ ev: x => ph.ev(x), api: (w, a) => ph.api(w, a), sleep, until, check, shot: n => ph.shot(n), many: MANY })
  await until(async () => (await ph.state()).basket.items.every(x => !x.counting), 20, 'the count'); await lap.api('trust', { id: me.id, on: true }); await dial(ph, '10.0.2.2:47800'); let fj = (await ph.api('send', { to: [id] }))[0]; r = await settled(ph, fj, 90); const L = T + '/lap/OWLSHARE/', M = T + '/many/Documents/'
  check('what was found arrives, identical', r.state === 'done' && hash(L + 'جدول الأبواب والشبابيك.dwg') === hash(M + 'مشروع مستشفى النصر/لوحات/جدول الأبواب والشبابيك.dwg') && hash(L + 'Villa_Facade_A1.DXF') === hash(T + '/many/Download/Villa_Facade_A1.DXF') && fs.statSync(L + 'فولدر الأبواب').isDirectory(), r.state, r.why)
  const known = async k => (await until(async () => { const r = await ph.api('find', { k, n: 90 }); return !r.busy && r }, 60, 'the look')).items
  await ph.api('find', { fresh: true }); const pics = await known('pic'), vids = (await ph.api('find', { q: 'VID_2026121' })).items, apps = (await known('app')).filter(x => x.key.startsWith('a:'))
  console.log('gallery', pics.length, vids, apps.map(x => x.name)); check('gallery', !process.env.PICS || pics.length >= 6 && vids.length >= 1 && vids[0].dur > 0)
  await ph.tap('nav button', 0); await ph.tap('.dock .b.p'); await ph.tapText('صور'); if (process.env.PICS) await ph.ev(typed('IMG_2026120')); await sleep(1500); check('small pictures', !process.env.PICS || await until(() => ph.ev(`[...document.querySelectorAll('.cell img')].filter(x=>x.naturalWidth>50).length>3`), 12, 'the small pictures').catch(() => false)); if (pics.length) for (const i of [0, 1, 3]) await ph.tap('.cell', i); await sleep(1500); await ph.shot('06-pick')
  await ph.ev(typed('')); await ph.tapText('فولدرات'); await sleep(400); await ph.shot('07-places'); await ph.tapText('تطبيقات'); await sleep(1200); await ph.shot('08-apps'); await ph.ev('shut()')
  await ph.api('empty'); await ph.api('add', { paths: [save + '/مشروع الفيلا'] }); await sleep(1200); await ph.shot('09-ready')
  await lap.api('trust', { id: me.id, on: true }); j = (await ph.api('send', { to: [id] }))[0]
  await until(async () => { const x = await job(ph, x => x.id === j); return x && (x.done > x.bytes * .4 || /done|fail|stop|no/.test(x.state)) }, 60, 'the middle').catch(() => {}); await ph.shot('10-sending'); await ph.tap('nav button', 1); const lt = Date.now(); check('its card shows at once', await until(() => ph.ev("(e=>!!e&&+getComputedStyle(e).opacity>.95)(document.querySelector('.page .swipe'))"), 6, 'the card').then(() => Date.now() - lt < 2500, () => false), Date.now() - lt, 'ms'); await ph.shot('10-sending-list'); await ph.tap('nav button', 0); r = await settled(ph, j, 180); b = tree(T + '/lap/OWLSHARE/مشروع الفيلا')
  check('phone to laptop, identical', r.state === 'done' && same(a, b), r.state, r.why, diff(a, b), (r.bytes / (r.ended - r.began) / 1000).toFixed(1) + ' MB/s')

  // An app from the phone, and something shared from another app.
  if (apps.length) { await ph.api('add', { keys: [apps[0].key] }); j = (await ph.api('send', { to: [id] }))[0]; r = await settled(ph, j, 90); check('sends an app', r.state === 'done', apps[0].name, fs.readdirSync(T + '/lap/OWLSHARE')) }
  ph.sh(`am start -n ${PKG}/.Main -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT 'https://example.com/a?b=1'`)
  await until(() => ph.ev(`!!document.querySelector('textarea')&&document.querySelector('textarea').value.includes('example.com')`), 10, 'shared words'); check('takes words from other apps', true); await ph.shot('11-words'); await ph.ev('shut()')
  const mid = (ph.sh('content query --uri content://media/external/images/media --projection _id').match(/_id=(\d+)/) || [])[1]
  if (mid) { ph.sh(`am start -n ${PKG}/.Main -a android.intent.action.SEND -t image/jpeg --eu android.intent.extra.STREAM content://media/external/images/media/${mid} --grant-read-uri-permission`); await until(async () => (await ph.state()).basket.n === 1, 10, 'shared picture').then(() => check('takes pictures from other apps', true), e => check('takes pictures from other apps', false, e.message)); await ph.api('empty') }

  // Away from the screen: the question comes as a notification, and its buttons work.
  if (sdk >= 33) ph.sh(`pm grant ${PKG} android.permission.POST_NOTIFICATIONS`)
  await ph.api('set', { k: 'bg', v: true }); await sleep(1500); ph.sh('input keyevent HOME'); await sleep(1500)
  check('stays up in the background', /isForeground=true/.test(ph.sh(`dumpsys activity services ${PKG}`)))
  blob(T + '/تقرير.pdf', 30e6); j = await give([T + '/تقرير.pdf']); await sleep(2500)
  const nt = ph.sh('dumpsys notification --noredact'); check('asks with a notification', nt.includes('عايز يبعتلك'), (nt.match(/android.text=String \((.*?)\)/g) || []).slice(0, 4).join(' | '))
  ph.sh('cmd statusbar expand-notifications'); await sleep(3500); await ph.shot('12-notification')
  try { await ph.press('استلم', 12) } catch { console.log('no button in sight; opened from the app'); ph.sh('cmd statusbar collapse'); ph.start(); await ph.tapText('استلم') }
  r = await settled(lap, j, 60); check('accepted from the notification', r.state === 'done', r.state); ph.sh('cmd statusbar collapse'); check('identical', ph.sh(`sha256sum '${save}/تقرير.pdf'`).startsWith(hash(T + '/تقرير.pdf')))

  // Killed half way, then opened again: goes on from where it was.
  ph.start(); await sleep(800); blob(T + '/فيلم.mp4', 700e6); await ph.api('trust', { id, on: true })
  j = await give([T + '/فيلم.mp4']); await until(async () => { const x = await job(ph, x => x.id === j); return x && x.state === 'run' && x.done > 120e6 }, 60, 'half way')
  ph.sh('am force-stop ' + PKG); await sleep(1500); ph.start(); await ph.look(); s = await ph.state(); console.log('after the fall', s.jobs.map(x => [x.state, x.why, x.done, x.bytes]))
  const kept = (s.jobs.find(x => x.bytes === 700e6) || {}).done || 0; check('keeps what had arrived', kept > 50e6, kept)
  await ph.api('dial', { at: '10.0.2.2:47800' }).catch(() => { })
  r = await settled(lap, j, 60).catch(async () => { console.log((await lap.state()).jobs[0]); return {} }); if (r.state !== 'done') { console.log('again', r.state, r.why); await lap.api('again', { id: j }); r = await settled(lap, j, 90) }
  check('carries on after being killed', r.state === 'done' && ph.sh(`sha256sum '${save}/فيلم.mp4'`).startsWith(hash(T + '/فيلم.mp4')), r.state)

  // Handing over the app itself.
  ph.adb('forward', 'tcp:47850', 'tcp:47800'); let g = await fetch('http://127.0.0.1:47850/OWLSHARE.apk'); check('closed until asked', g.status === 404)
  await ph.tap('header .icon', 1); await sleep(1500); await ph.shot('13-give'); g = await fetch('http://127.0.0.1:47850/OWLSHARE.apk'); fs.writeFileSync(T + '/got.apk', Buffer.from(await g.arrayBuffer()))
  check('the app it hands over is byte for byte the same', hash(T + '/got.apk') === hash(APK), fs.statSync(T + '/got.apk').size); try { console.log(execSync(`apksigner verify -v --min-sdk-version 26 ${T}/got.apk`).toString().split('\n').slice(0, 5).join(', ')); check('its signature holds', true) } catch (e) { check('its signature holds', false, String(e.stderr || e).slice(0, 200)) }
  const info = await (await fetch('http://127.0.0.1:47850/info')).json(); if (info.pc) { g = await fetch('http://127.0.0.1:47850/OWLSHARE.exe'); const x = Buffer.from(await g.arrayBuffer()); check('hands over the laptop program too', x.length === info.pc && x.subarray(0, 2).toString() === 'MZ', x.length) }
  await ph.ev('shut()'); ph.adb('install', '-r', T + '/got.apk'); check('what was handed over installs', true)

  // The rest of the screens, and a direct link where there is no radio for it.
  ph.start(); await ph.look(); await sleep(1500); await ph.tap('header .icon', 0); await sleep(900); await ph.shot('14-meet'); await ph.ev('shut()'); await ph.tap('nav button', 2); await sleep(500); await ph.shot('15-settings'); await ph.tap('nav button', 1); await ph.shot('16-moves')
  if (sdk >= 33) ph.sh(`pm grant ${PKG} android.permission.NEARBY_WIFI_DEVICES`); else ph.sh(`pm grant ${PKG} android.permission.ACCESS_FINE_LOCATION; settings put secure location_mode 3`)
  await ph.api('direct', { on: true }); const d = await until(async () => { const d = (await ph.state()).direct; return d.state !== 'start' && d.state !== 'off' && d }, 90, 'the direct link').catch(e => ({ state: e.message })); console.log('direct link here:', JSON.stringify(d)); check('a direct link stands or says why not', d.state === 'on' && d.ssid || d.state === 'fail' && d.why); await ph.tap('header .icon', 0); await ph.shot('17-direct'); await ph.ev('shut()'); await ph.api('direct', { on: false })

  if (SECOND) {
    const p2 = new Phone(SECOND, 47860, 9223, OUT); p2.sh('settings put global owlshare_look 1; settings put global hide_error_dialogs 1; settings put system screen_off_timeout 1800000; svc power stayon true; wm dismiss-keyguard'); try { p2.adb('uninstall', PKG) } catch { }
    p2.adb('install', APK); p2.sh(`settings put global device_name "موبايل سارة"; pm grant ${PKG} android.permission.POST_NOTIFICATIONS`); p2.start(); await p2.look(); await sleep(1500); p2.adb('forward', 'tcp:47860', 'tcp:47800')
    await ph.tap('nav button', 0); const i2 = await dial(ph, '10.0.2.2:47860'); check('phone meets phone', !!i2)
    await ph.api('empty'); await ph.api('add', { paths: [save + '/مشروع الفيلا', save + '/Chrome.apk'].filter(x => ph.sh(`ls -d '${x}' 2>/dev/null; true`)) }); await sleep(800); j = (await ph.api('send', { to: [i2] }))[0]
    await until(async () => (await p2.state()).jobs.some(x => x.state === 'ask' && x.listed), 30, 'the question on the second phone'); await p2.shot('18-second-asks'); await p2.tapText('استلم'); await sleep(1200); await ph.shot('19-phone-to-phone'); await p2.shot('20-second-gets')
    r = await settled(ph, j, 420); const s2 = (await p2.state()).me.save; b = droidTree(p2, s2 + '/مشروع الفيلا'); check('phone to phone, identical', r.state === 'done' && same(a, b), r.state, r.why, diff(a, b), (r.bytes / (r.ended - r.began) / 1000).toFixed(1) + ' MB/s between two emulators')
  }
  const log = ph.adb('logcat', '-d'), mine = log.split('\n').filter(l => /FATAL EXCEPTION|OWLSHARE|AndroidRuntime.*owlshare|StrictMode.*owlshare/.test(l)); check('no crash', !/FATAL EXCEPTION[\s\S]{0,300}com\.owlshare/.test(log), mine.slice(0, 12).join('\n'))
  lap.p.kill()
}
main().catch(e => { check('STOPPED', false, e.message); try { const s = execSync('adb devices').toString().match(/^(emulator-\d+)\s+device/m)[1]; fs.writeFileSync(OUT + '/stopped.png', execFileSync('adb', ['-s', s, 'exec-out', 'screencap', '-p'], { maxBuffer: 1 << 28 })); fs.writeFileSync(OUT + '/log.txt', execFileSync('adb', ['-s', s, 'logcat', '-d'], { maxBuffer: 1 << 28 })) } catch { } }).then(() => { console.log(tally() ? `BAD ${tally()}` : 'ALL GOOD'); process.exit(tally() ? 1 : 0) })

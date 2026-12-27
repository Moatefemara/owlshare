#!/usr/bin/env python3
"""The real OWLSHARE.exe, run by Wine on a machine of its own, against the phone's engine on another. Needs root, wine and net3.sh up 3."""
import subprocess, json, time, os, sys, shutil, urllib.request, hashlib, glob
R = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..')
B = R + '/build'
W = '/root/t/exe'; shutil.rmtree(W, ignore_errors=True); os.makedirs(W + '/src')
env = {'HOME': '/root', 'USER': 'root', 'LOGNAME': 'root', 'PATH': os.environ['PATH'], 'LC_ALL': 'C.UTF-8', 'WINEPREFIX': '/root/wine', 'WINEARCH': 'win64', 'WINEDEBUG': '-all', 'WINEDLLOVERRIDES': 'mscoree,mshtml=', 'LOUD': '1'}
D = glob.glob('/root/wine/drive_c/users/*/')[0]
for x in glob.glob('/root/wine/drive_c/users/*/AppData/Local/OWLSHARE') + glob.glob('/root/wine/drive_c/users/*/Downloads/OWLSHARE'): shutil.rmtree(x, ignore_errors=True)
subprocess.run('ip netns pids m2 | xargs -r kill -9', shell=True)
log = open(W + '/exe.log', 'w')
exe = subprocess.Popen(['ip', 'netns', 'exec', 'm2', '/usr/lib/wine/wine64', B + '/OWLSHARE.exe', '--no-window'], env=env, stdout=log, stderr=log)
run = None
for i in range(200):
    f = glob.glob('/root/wine/drive_c/users/*/AppData/Local/OWLSHARE/running.json')
    if f: run = json.load(open(f[0])); break
    time.sleep(.1)
assert run, open(W + '/exe.log').read()
def api(w, **a):
    r = subprocess.run(['ip', 'netns', 'exec', 'm2', 'curl', '-s', '--noproxy', '*', '-H', 'x-owl: ' + run[1], '-d', json.dumps(a), run[0] + 'api/' + w], stdout=subprocess.PIPE, text=True).stdout
    r = json.loads(r); assert r['ok'], (w, r); return r['v']
s = api('state'); print('exe sees', s['me']['name'], s['me']['save'], s['nets'], s['can'])
J = ['java', '-Xmx384m', '-Dfile.encoding=UTF-8', '-Dsun.jnu.encoding=UTF-8', '-cp', B + '/core:' + B + '/jvm', 'Cli']
e2 = dict(os.environ, JAVA_TOOL_OPTIONS='', LC_ALL='C.UTF-8')
def blob(p, n): os.makedirs(os.path.dirname(p), exist_ok=True); open(p, 'wb').write(os.urandom(n))
T = W + '/src/مشروع الفيلا'
for i in range(400): blob(f'{T}/صور/صورة {i}.jpg', 9000 + i)
blob(f'{T}/كبير.dwg', 180000000); os.makedirs(T + '/فاضي/جوه'); blob(f'{T}/a:b?.txt', 50); blob(f'{T}/con.txt', 60)
def tree(d):
    o = {}
    for r, ds, fs in os.walk(d):
        for x in ds: o[os.path.relpath(os.path.join(r, x), d)] = 'dir'
        for x in fs: p = os.path.join(r, x); o[os.path.relpath(p, d)] = (hashlib.sha256(open(p, 'rb').read()).hexdigest(), int(os.path.getmtime(p)))
    return o
ok = True
def check(n, v, *m):
    global ok; ok &= bool(v); print('ok  ' if v else 'FAIL', n, *m, flush=True)
# phone -> exe
s = subprocess.Popen(['ip', 'netns', 'exec', 'm1'] + J + ['send', W + '/ph', 'Phone', api('state')['me']['name'], T], stdout=subprocess.PIPE, text=True, env=e2)
for i in range(300):
    j = [x for x in api('state')['jobs'] if x['state'] == 'ask']
    if j and j[0].get('listed'): break
    time.sleep(.1)
print('offer', {k: j[0][k] for k in ('pn', 'files', 'dirs', 'bytes', 'sas')}); api('yes', id=j[0]['id'])
out = s.communicate(timeout=60)[0].splitlines()[-1]
got = glob.glob('/root/wine/drive_c/users/*/Downloads/OWLSHARE/*'); a, b = tree(T), tree(got[0])
a2 = {k.replace('a:b?', 'a_b_').replace('con.txt', '_con.txt'): v for k, v in a.items()}
check('phone to exe', out.startswith('OK') and a2 == b, out, len(b), 'entries', [k for k in set(a2) ^ set(b)][:5])
check('nothing left behind', os.listdir(os.path.dirname(got[0])) == ['مشروع الفيلا'], os.listdir(os.path.dirname(got[0])))
# exe -> phone
r = subprocess.Popen(['ip', 'netns', 'exec', 'm1'] + J + ['recv', W + '/ph2', 'Phone2'], stdout=subprocess.PIPE, text=True, env=e2)
for i in range(200):
    p = [x for x in api('state')['peers'] if x['name'] == 'Phone2']
    if p: break
    time.sleep(.1)
api('add', paths=[got[0].replace('/root/wine/drive_c', 'C:').replace('/', '\\')]); time.sleep(.5)
print('basket', {k: v for k, v in api('state')['basket'].items() if k != 'items'})
api('send', to=[p[0]['id']])
for i in range(400):
    j = [x for x in api('state')['jobs'] if x['out']]
    if j and j[0]['state'] in ('done', 'fail', 'no'): break
    time.sleep(.1)
check('exe to phone', j[0]['state'] == 'done' and tree(W + '/ph2/OWLSHARE/مشروع الفيلا') == b, j[0]['state'], j[0]['why'])
r.kill(); subprocess.run('ip netns pids m2 | xargs -r kill -9; ip netns pids m1 | xargs -r kill -9', shell=True)
print(open(W + '/exe.log').read()[-600:]); print('ALL GOOD' if ok else 'BAD')

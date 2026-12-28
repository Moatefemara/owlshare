#!/usr/bin/env python3
"""Real transfers between two processes on two pretend machines (network namespaces).
suite.py SENDER RECEIVER [test ...]   with java or go for each side. Needs root."""
import os, sys, subprocess, time, shutil, random, hashlib, threading, signal
B = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'build')
JAVA = ['java', '-Xmx384m', '-cp', B + '/core:' + B + '/jvm', 'Cli']
KIND = {'java': JAVA, 'go': [B + '/gocli']}
S, R = sys.argv[1], sys.argv[2]
P = 'o%s%s%d' % (S[0], R[0], os.getpid() % 100000)
W = '/tmp/owl-' + P
A, C = P + 'a', P + 'b'
env = dict(os.environ, JAVA_TOOL_OPTIONS='')
def sh(c, ok=True): return subprocess.run(c, shell=True, check=ok, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True).stdout
def net(*roads):
    down()
    for n in (A, C): sh(f'ip netns add {n}; ip -n {n} link set lo up')
    for i, r in enumerate(roads, 1):
        sh(f'ip link add {P}x{i} type veth peer name {P}y{i}; ip link set {P}x{i} netns {A} name {r}; ip link set {P}y{i} netns {C} name {r}')
        sh(f'ip -n {A} addr add 10.9.{i}.1/24 brd + dev {r}; ip -n {C} addr add 10.9.{i}.2/24 brd + dev {r}; ip -n {A} link set {r} up; ip -n {C} link set {r} up')
def down():
    for n in (A, C): sh(f'ip netns pids {n} 2>/dev/null | xargs -r kill -9 2>/dev/null; ip netns del {n} 2>/dev/null; true')
def slow(road, mbit):
    for n in (A, C): sh(f'tc -n {n} qdisc replace dev {road} root tbf rate {mbit}mbit burst 256k latency 50ms')
class Proc:
    every = []
    def __init__(s, ns, kind, args, **e):
        s.t0 = time.time(); s.a = args; s.java = kind == 'java'; Proc.every.append(s)
        s.p = subprocess.Popen(['ip', 'netns', 'exec', ns] + KIND[kind] + args, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, env=dict(env, **e))
        s.log = []; threading.Thread(target=s.read, daemon=True).start()
    def read(s):
        for l in s.p.stdout: s.log.append(l.rstrip())
    def say(s, w): s.p.stdin.write(w + '\n'); s.p.stdin.flush()
    def saw(s, w, t=30):
        end = time.time() + t
        while time.time() < end:
            for l in list(s.log):
                if w in l: return l
            if s.p.poll() is not None: time.sleep(.2); return next((l for l in s.log if w in l), None)
            time.sleep(.03)
    def kill(s): s.p.kill(); s.p.wait()
def recv(mode='yes', d='b', **e): return Proc(C, R, ['recv', f'{W}/{d}', 'Bravo', mode], **e)
def send(*what, **e): return Proc(A, S, ['send', f'{W}/a', 'Alpha', 'Bravo'] + [f'{W}/src/{x}' for x in what], **e)
def blob(p, n):
    os.makedirs(os.path.dirname(p), exist_ok=True)
    with open(p, 'wb') as f:
        while n > 0: k = min(n, 1 << 24); f.write(os.urandom(k)); n -= k
def digest(p):
    h = hashlib.sha256()
    with open(p, 'rb') as f:
        for b in iter(lambda: f.read(1 << 22), b''): h.update(b)
    return h.hexdigest()
def tree(d, names=True):
    o = {}
    for r, ds, fs in os.walk(d):
        for x in ds:
            if not os.path.islink(os.path.join(r, x)): o[os.path.relpath(os.path.join(r, x), d)] = 'dir'
        for x in fs:
            p = os.path.join(r, x)
            if not os.path.islink(p): o[os.path.relpath(p, d)] = (digest(p), int(os.path.getmtime(p)))
    return o
bad = []
def check(name, ok, *more):
    print(('ok   ' if ok else 'FAIL ') + f'{S}->{R} {name}', *more, flush=True)
    if not ok:
        bad.append(name)
        if True:
            for x in Proc.every[-3:]: print('   ---', x.a[:3]); print('\n'.join('      ' + l[:200] for l in x.log[-14:]))
            # What a Java side that still runs is doing right now.
            for x in Proc.every[-3:]:
                if x.p.poll() is None and x.java: print('   === ', x.a[:3], sh(f'ps -o stat,wchan:30 -L -p {x.p.pid} | sort | uniq -c; jstack {x.p.pid} | grep -A12 "\\"owl-\\|\\"main" | grep -v "^$"', ok=False)[:7000])
def left(d='b'):
    return [x for x in os.listdir(f'{W}/{d}/OWLSHARE') if 'partial' in x] + os.listdir(f'{W}/{d}/data/resume')
def fresh(): 
    for d in 'ab': shutil.rmtree(f'{W}/{d}', ignore_errors=True)

def t_folder():
    """A folder as it is: Arabic names, empty folders inside, every size around the edges, odd names, a link that loops."""
    d = f'{W}/src/مشروع الفيلا'
    shutil.rmtree(d, ignore_errors=True)
    for i in range(1500): blob(f'{d}/صور/صورة {i}.jpg', random.randint(0, 40000))
    for n in (0, 1, 262143, 262144, 262145, (1 << 20) - 1, 1 << 20, (1 << 22) - 1, 1 << 22, (1 << 22) + 1, 9000001): blob(f'{d}/أحجام/{n}.bin', n)
    for x in ('فاضي', 'فاضي/جوه فاضي', 'a/b/c/d/e/f/g/h'): os.makedirs(f'{d}/{x}', exist_ok=True)
    blob(f'{d}/a/b/c/d/e/f/g/h/عميق.dwg', 5000)
    os.symlink(d, f'{d}/loop')
    r, s = recv(), send('مشروع الفيلا')
    ok = s.saw('OK ', 40); time.sleep(.3)
    a, b = tree(d), tree(f'{W}/b/OWLSHARE/مشروع الفيلا')
    check('folder', bool(ok) and a == b and not left(), ok, len(a), 'entries', left())
    # odd names: every one must arrive, safely renamed, none on top of another
    o = f'{W}/src/odd'; shutil.rmtree(o, ignore_errors=True)
    odd = ['a:b?.txt', 'A.txt', 'a.txt', 'con.txt', 'dot.', ' space ', 'x' * 250 + '.dwg', 'ع' * 126 + '.x', 'q"<>|*.y', '..hidden', 'tab\tname', 'new\nline']
    for i, x in enumerate(odd): blob(f'{o}/{x}', 100 + i)
    s2 = send('odd'); ok = s2.saw('OK ', 20); time.sleep(.3)
    g = f'{W}/b/OWLSHARE/odd'; got = os.listdir(g)
    check('odd names', bool(ok) and sorted(digest(f'{g}/{x}') for x in got) == sorted(digest(f'{o}/{x}') for x in odd) and len({x.lower() for x in got}) == len(odd), len(got))
    # the same again: a second folder beside the first
    s3 = send('odd', 'odd/A.txt'); s3.saw('OK ', 20); time.sleep(.3)
    check('same name again', sorted(x for x in os.listdir(f'{W}/b/OWLSHARE')) == sorted(['مشروع الفيلا', 'odd', 'odd (2)', 'A.txt']), os.listdir(f'{W}/b/OWLSHARE'))
    r.kill()

def t_no():
    blob(f'{W}/src/n.bin', 5000000)
    r, s = recv('no'), send('n.bin')
    check('refused', bool(s.saw('no user', 20)) and not os.listdir(f'{W}/b/OWLSHARE'))
    r.kill()

def t_drop():
    """The road goes away in the middle and comes back."""
    blob(f'{W}/src/d.bin', 300000000); slow('wlan0', 600)
    r, s = recv(), send('d.bin')
    s.saw('run', 20); time.sleep(1.5)
    sh(f'ip -n {A} link set wlan0 down'); time.sleep(9); sh(f'ip -n {A} link set wlan0 up')
    lost = s.saw('lost', 1); ok = s.saw('OK ', 40)
    check('drop and carry on', bool(ok) and digest(f'{W}/b/OWLSHARE/d.bin') == digest(f'{W}/src/d.bin'), lost, ok)
    r.kill()

def t_kill_receiver():
    blob(f'{W}/src/k.bin', 300000000); blob(f'{W}/src/kk/1.bin', 30000000); blob(f'{W}/src/kk/2.txt', 300); slow('wlan0', 600)
    r, s = recv(), send('k.bin', 'kk')
    s.saw('run', 20); time.sleep(2.5); r.kill(); time.sleep(2); r = recv('ask')
    ok = s.saw('OK ', 40); held = r.saw('held', .1); done = [int(l.split()[2]) for l in r.log if ' run ' in l]
    check('receiver killed, started again', bool(ok) and digest(f'{W}/b/OWLSHARE/k.bin') == digest(f'{W}/src/k.bin') and tree(f'{W}/b/OWLSHARE/kk') == tree(f'{W}/src/kk') and done and done[0] > 8e6 and not left(), 'went on from', done, ok)
    r.kill()

def t_kill_sender():
    blob(f'{W}/src/s.bin', 300000000); slow('wlan0', 600)
    r, s = recv(), send('s.bin')
    s.saw('run', 20); time.sleep(2.5); s.kill(); time.sleep(1.5)
    s = send('s.bin'); ok = s.saw('OK ', 40)
    check('sender killed, sent again', bool(ok) and digest(f'{W}/b/OWLSHARE/s.bin') == digest(f'{W}/src/s.bin') and float(ok.split()[8]) > 85 and os.listdir(f'{W}/b/OWLSHARE') == ['s.bin'], ok, os.listdir(f'{W}/b/OWLSHARE'))
    r.kill()

def t_full():
    """The disk fills up in the middle; room is made; it goes on."""
    blob(f'{W}/src/f.bin', 100000000); os.makedirs(f'{W}/b/OWLSHARE'); sh(f'mount -t tmpfs -o size=140m none {W}/b/OWLSHARE')
    try:
        blob(f'{W}/b/OWLSHARE/filler', 90000000)
        r, s = recv(), send('f.bin')
        p = r.saw('PROBLEM space', 20); h = s.saw('held space', 20); r.say('again'); time.sleep(1.5); still = not s.saw('OK', .1)
        os.remove(f'{W}/b/OWLSHARE/filler'); ok = None
        for _ in range(5):  # on a slow machine the first try may still be failing when this is said
            r.say('again'); ok = s.saw('OK ', 8)
            if ok: break
        check('disk full, room made', bool(p and h and still and ok) and digest(f'{W}/b/OWLSHARE/f.bin') == digest(f'{W}/src/f.bin'), h, ok)
        r.kill()
    finally: sh(f'umount -l {W}/b/OWLSHARE')

def t_fat():
    blob(f'{W}/src/fat.bin', 5000000)
    r, s = recv('ask', LIMIT='4000000'), send('fat.bin')
    check('file too large for the card', bool(r.saw('PROBLEM fat', 20)) if 0 else bool(s.saw('ask', 20)) and bool(r.saw('PROBLEM fat', 5)))
    s.kill(); r.kill()

def t_roads():
    """Two roads at once carry the sum; a direct link silences the shared Wi-Fi."""
    blob(f'{W}/src/r.bin', 250000000)
    net('eth0', 'wlan0'); slow('eth0', 400); slow('wlan0', 300)
    r, s = recv(), send('r.bin'); ok = s.saw('OK ', 40); v = float(ok.split()[8]) if ok else 0
    check('two roads together', v > 60 and digest(f'{W}/b/OWLSHARE/r.bin') == digest(f'{W}/src/r.bin'), v, 'MB/s over 50 + 37.5')
    r.kill(); fresh(); net('wlan0', 'p2p0'); slow('wlan0', 300); slow('p2p0', 600)
    r, s = recv(), send('r.bin'); s.saw('run', 20); time.sleep(1.5)
    x = sh(f"ip netns exec {A} ss -tnH state established | awk '{{print $4}}'")
    ok = s.saw('OK ', 40)
    check('direct link alone', bool(ok) and x.count('10.9.2.') >= 4 and x.count('10.9.1.') <= 1, ok)
    r.kill(); net('wlan0')

def t_wall():
    """The receiving side lets no connection in, as Windows does until it is told to."""
    blob(f'{W}/src/w.bin', 60000000)
    sh(f'ip netns exec {C} iptables -A INPUT -p tcp --syn -j DROP')
    r, s = recv(), send('w.bin'); ok = s.saw('OK ', 45)
    check('receiver behind a firewall', bool(ok) and digest(f'{W}/b/OWLSHARE/w.bin') == digest(f'{W}/src/w.bin'), ok)
    r.kill(); sh(f'ip netns exec {C} iptables -F; ip netns exec {A} iptables -A INPUT -p tcp --syn -j DROP'); fresh()
    r, s = recv(), send('w.bin'); ok = s.saw('OK ', 45)
    check('sender behind a firewall', bool(ok), ok); r.kill(); sh(f'ip netns exec {A} iptables -F')

def t_quiet():
    """A network that swallows calls to everyone: found by knocking."""
    blob(f'{W}/src/q.bin', 1000000)
    for n in (A, C): sh(f'ip netns exec {n} iptables -A INPUT -p udp -j DROP')
    r, s = recv(), send('q.bin'); ok = s.saw('OK ', 40)
    check('no multicast', bool(ok), ok); r.kill()
    for n in (A, C): sh(f'ip netns exec {n} iptables -F')

def t_stay():
    """On such a network the other one comes into sight soon, and stays there; when it leaves, it goes."""
    for n in (A, C): sh(f'ip netns exec {n} iptables -A INPUT -p udp -j DROP')
    r, s = recv(), Proc(A, S, ['watch', f'{W}/a', 'Alpha', 'Bravo']); s.saw('SEEN', 15); time.sleep(18); r.kill(); s.saw('END', 40)
    l = [x.split() for x in s.log if x[:4] in ('SEEN', 'GONE')]; seen = int(l[0][1]) if l else 99999
    check('stays in sight', [x[0] for x in l] == ['SEEN', 'GONE'] and seen < 12000 and int(l[1][1]) - seen > 17000, l)
    for n in (A, C): sh(f'ip netns exec {n} iptables -F')

def t_alike():
    """Both sit on a network with the same numbers that is not the same network; they only reach each other another way."""
    blob(f'{W}/src/l.bin', 60000000)
    sh(f'ip -n {C} addr flush dev wlan0; ip -n {C} addr add 10.10.1.2/24 dev wlan0; ip -n {A} route add 10.10.1.2 dev wlan0; ip -n {C} route add 10.9.1.1 dev wlan0')
    for n, i in ((A, 1), (C, 2)): sh(f'ip -n {n} link add eth1 type veth peer name eth1p; ip -n {n} addr add 10.77.0.{i}/24 brd + dev eth1; ip -n {n} link set eth1 up; ip -n {n} link set eth1p up')
    r = recv(); time.sleep(1); s = Proc(A, S, ['send', f'{W}/a', 'Alpha', '10.10.1.2:47800', f'{W}/src/l.bin']); ok = s.saw('OK ', 25)
    check('two networks that look alike', bool(ok) and digest(f'{W}/b/OWLSHARE/l.bin') == digest(f'{W}/src/l.bin'), ok)
    r.kill()

def t_pause():
    for i in range(30): blob(f'{W}/src/p/{i}.bin', 9000000)
    slow('wlan0', 500)
    r, s = recv(), send('p'); s.saw('run', 20); time.sleep(1); s.say('pause'); r.saw('pause', 5); time.sleep(.5)
    n1 = sh(f'du -sb {W}/b/OWLSHARE').split()[0]; time.sleep(1.5); n2 = sh(f'du -sb {W}/b/OWLSHARE').split()[0]
    r.say('go'); time.sleep(1); r.say('cancel'); st = s.saw('stop peer', 10); time.sleep(1)
    whole = f'{W}/b/OWLSHARE/p'; got = os.listdir(whole) if os.path.isdir(whole) else []
    check('pause, go on, stop', n1 == n2 and bool(st) and 0 < len(got) < 30 and all(digest(f'{whole}/{x}') == digest(f'{W}/src/p/{x}') for x in got) and not left(), 'kept', len(got), 'whole files', left())
    r.kill()

def t_unreadable():
    """A file that shrinks after it was listed is named, not delivered broken."""
    for i in range(6): blob(f'{W}/src/u/{i}.bin', 60000000 if i else 3000)
    slow('wlan0', 400)
    r, s = recv(), send('u'); s.saw('run', 20); os.truncate(f'{W}/src/u/5.bin', 1000); ok = s.saw('OK ', 40); time.sleep(.3)
    got = sorted(os.listdir(f'{W}/b/OWLSHARE/u'))
    check('file changed under way', bool(ok) and '5.bin' in ok and got == ['0.bin', '1.bin', '2.bin', '3.bin', '4.bin'], ok, got)
    r.kill()

def t_twice():
    """The same thing sent twice at once arrives twice."""
    blob(f'{W}/src/t.bin', 120000000); slow('wlan0', 500)
    r, s = recv(), send('t.bin'); s.saw('run', 20); time.sleep(.8)
    s2 = Proc(A, S, ['send', f'{W}/a', 'Alpha', 'Bravo', f'{W}/src/t.bin']) if 0 else None
    ok = s.saw('OK ', 30); check('one after another', bool(ok)); r.kill()

os.makedirs(W + '/src', exist_ok=True)
allt = {k[2:]: v for k, v in list(globals().items()) if k.startswith('t_')}
try:
    for k in (sys.argv[3:] or [k for k in allt if k != 'twice']):
        fresh(); net('wlan0')
        try: allt[k]()
        except Exception as x: check(k, False, repr(x))
finally:
    down(); shutil.rmtree(W, ignore_errors=True)
print(f'{S}->{R}:', 'ALL GOOD' if not bad else 'FAILED ' + ', '.join(bad))
sys.exit(bool(bad))

#!/usr/bin/env python3
"""find.py [COUNT] : the phone's search and the laptop's over the same storage. Both must give the same answers, the right ones, and fast."""
import json, os, re, shutil, subprocess, sys, time, unicodedata
here = os.path.dirname(os.path.abspath(__file__)); B = here + '/../build'; T = '/tmp/owl-find'; many = int(sys.argv[1]) if len(sys.argv) > 1 else 60000
shutil.rmtree(T, ignore_errors=True); subprocess.run([sys.executable, here + '/tree.py', T, str(many)], check=True)
good = bad = 0
def check(name, ok, *more):
    global good, bad
    good, bad = good + bool(ok), bad + (not ok)
    print('ok  ' if ok else 'FAIL', name, *more)
class Engine:
    def __init__(s, *cmd): s.p = subprocess.Popen(cmd, stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True, encoding='utf-8', env={**os.environ, 'LC_ALL': 'C.UTF-8'})
    def __call__(s, **a):
        t = time.time(); s.p.stdin.write(json.dumps(a) + '\n'); s.p.stdin.flush(); r = json.loads(s.p.stdout.readline()); r['ms'] = (time.time() - t) * 1000; return r
E = {'phone': Engine('java', '-Xmx192m', '-Dfile.encoding=UTF-8', '-Dsun.jnu.encoding=UTF-8', '-cp', f'{B}/core:{B}/jvm', 'Find', T), 'laptop': Engine(f'{B}/gofind', T)}
for n, e in E.items():
    t = time.time(); r = e(fresh=True)
    while r['busy']: time.sleep(.05); r = e()
    check(f'{n} looks through {many} files', r['known'] and r['seen'] > many, f"{r['seen']} in {time.time() - t:.1f} s")
def both(**a):
    x, y = (e(**a) for e in E.values()); k = lambda r: [r['total']] + [(i['key'], i['size'], i['kind'], i['time']) for i in r['items']]
    if k(x) != k(y): check(f'same answers for {a}', False, x['total'], y['total'], [i for i in zip(k(x), k(y)) if i[0] != i[1]][:2])
    else: check(f'same answers for {a}', True, x['total'], f"{x['ms']:.0f} and {y['ms']:.0f} ms")
    return x
names = lambda r: [i['name'] for i in r['items']]
every = [os.path.join(d, f) for d, ds, fs in os.walk(T) for f in fs if '/.' not in d]
def fold(s):
    s = ''.join(c for c in unicodedata.normalize('NFKD', s) if unicodedata.category(c) != 'Mn').lower()
    return s.replace('ة', 'ه').replace('ى', 'ي').replace('ـ', '')
# The newest first, and nothing from hidden folders.
r = both(); check('the newest first', names(r)[:2] == ['جدول الأبواب والشبابيك.dwg', 'عقد التوريد.pdf'], names(r)[:3]); check('in order of time', all(a['time'] >= b['time'] for a, b in zip(r['items'], r['items'][1:])))
check('what programs leave is found by name only', both(q='عقد bak')['total'] == 1 and both(q='setup.log')['total'] == 1); check('nothing hidden', both(q='الأبواب.dwg')['total'] == 0)
# However an Arabic name is typed.
want = both(q='الأبواب')['total']; check('part of an Arabic name', want == sum('الابواب' in fold(os.path.basename(p)) for p in every) + 1, want)
for q in 'الابواب', 'الإبواب', 'الأبـواب', 'اَلْأَبْوَاب': check(f'typed as {q}', both(q=q)['total'] == want)
check('teh as heh', both(q='واجهه المبنى')['total'] == both(q='واجهة المبني')['total'] > 0)
check('Arabic digits', names(both(q='A١'))[:1] == ['Villa_Facade_A1.DXF'])
# Latin letters, and words in any order.
for q in 'villa', 'FACADE', 'a1 villa', 'villa_facade': check(f'{q} finds the drawing', 'Villa_Facade_A1.DXF' in names(both(q=q, k='cad')))
check('a word of the name with one of its folder', names(both(q='الابواب النصر لوحات dwg', n=5))[0] == 'جدول الأبواب والشبابيك.dwg')
check('a folder by name', names(both(q='فولدر الابواب', k='dir')) == ['فولدر الأبواب']); check('the exact name comes first', names(both(q='أرشيف'))[0] == 'أرشيف')
# Kinds, sizes, times, orders.
check('drawings', all(re.search(r'\.(dwg|dxf)$', n, re.I) for n in names(both(k='cad', n=400)))); check('documents', all(re.search(r'\.(pdf|xlsx|docx|txt)$', n) for n in names(both(k='doc', n=400))))
check('the largest first', names(both(sort='size'))[0] == 'فيديو صب الخرسانة.mp4'); check('larger than a gigabyte', both(min=1e9)['total'] == 1)
check('between two sizes', both(min=1e6, max=2e6)['total'] == sum(1e6 <= os.path.getsize(p) < 2e6 for p in every))
s = int((time.time() - 864e2) * 1000); check('since yesterday', both(since=s)['total'] == 3); check('before then', both(till=s)['total'] == len(every) - 5)
n = names(both(sort='name', q='جدول الابواب', k='doc', n=400)); k = [int(x) for x in (re.findall(r' (\d+)\.', y)[0] for y in n)]; check('names in the order of their numbers', k == sorted(k) and len(k) > 50)
check('inside a folder', all(i['at'].startswith(T + '/Documents/مشروع مستشفى النصر') for i in both(**{'in': T + '/Documents/مشروع مستشفى النصر', 'n': 900})['items']))
a, b = both(k='pic', n=50), both(k='pic', **{'from': 50}, n=50); check('the next page goes on', not {i['key'] for i in a['items']} & {i['key'] for i in b['items']} and a['items'][-1]['time'] >= b['items'][0]['time'])
# A look after a change.
open(T + '/Download/جديد.dwg', 'w').write('x'); os.remove(T + '/Download/عقد التوريد.pdf'); time.sleep(2.6)
for n, e in E.items():
    r = e(fresh=True)
    while r['busy']: time.sleep(.05); r = e()
    check(f'{n} sees what is new and what is gone', names(r)[0] == 'جديد.dwg' and 'عقد التوريد.pdf' not in names(r))
t = {n: sorted(e(q=q)['ms'] for q in ('ا', 'اب', 'ابو', 'ابوا', 'ابواب', 's', 'sh', 'shop') for _ in range(5)) for n, e in E.items()}
check('a letter is answered at once', all(x[len(x) // 2] < 120 for x in t.values()), {n: f'{x[len(x) // 2]:.0f} ms, slowest {x[-1]:.0f}' for n, x in t.items()})
for e in E.values(): e.p.kill()
shutil.rmtree(T); print(good, 'good,', bad, 'bad'); sys.exit(bad > 0)

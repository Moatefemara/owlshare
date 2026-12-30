#!/usr/bin/env python3
"""tree.py DIR COUNT : a storage as a busy engineer's looks, with COUNT small files under Arabic and English names, and a few that the tests look for.
SMALL=1 keeps every file under a few kilobytes, for a storage that has to be carried somewhere."""
import os, random, sys, time
top, many = sys.argv[1], int(sys.argv[2])
small = os.environ.get('SMALL'); R = random.Random(7); now = time.time()
A = 'مخطط الدور الأرضي,لوحة تسليح السقف,حصر البياض,جدول الأبواب,كشف توريدات,مستخلص رقم,محضر اجتماع,صورة الموقع,واجهة المبنى,قطاع أ أ'.split(',')
E = 'Shop drawing,Beam section,IMG,VID,Invoice,Site report,Schedule,Column layout,Scan,Report'.split(',')
X = 'jpg jpg jpg jpg png mp4 pdf pdf xlsx docx dwg dwg dxf mp3 zip txt bin'.split()
D = ['Download', 'DCIM/Camera', 'Documents/مشروع مستشفى النصر', 'Documents/مشروع مستشفى النصر/لوحات', 'Documents/Panels 2025', 'Pictures/Screenshots', 'Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Documents', 'Music']
D += [f'Documents/أرشيف/{y}/شهر {m}' for y in range(2020, 2027) for m in range(1, 13)]
for d in D: os.makedirs(os.path.join(top, d), exist_ok=True)
def put(p, size, age):
    p = os.path.join(top, p)
    with open(p, 'wb') as f: f.truncate(size)
    os.utime(p, (now - age, now - age))
for i in range(many):
    d, x = R.choice(D), R.choice(X)
    # The phone keeps what apps leave in this folder out of the latest files, unless it is of a kind people know.
    if d[:7] == 'Android' and x == 'bin': x = 'pdf'
    put(f"{d}/{R.choice(A if R.random() < .5 else E)} {i}.{x}", int(10 ** (R.uniform(1, 4) if small else R.uniform(3, 6.5))), R.uniform(3e5, 1.8e8))
put('Documents/مشروع مستشفى النصر/لوحات/جدول الأبواب والشبابيك.dwg', 2400000, 1200)
put('Documents/مشروع مستشفى النصر/حصر الأسقف ـ الدور الرابع.xlsx', 84000, 5000)
put('Download/Villa_Facade_A1.DXF', 910000, 90000)
put('Download/فيديو صب الخرسانة.mp4', 30000000 if small else 1400000000, 200000)
put('Download/عقد التوريد.pdf', 320000, 3000)
os.makedirs(os.path.join(top, 'Documents/فولدر الأبواب'), exist_ok=True)
os.makedirs(os.path.join(top, '.hidden'), exist_ok=True); put('.hidden/جدول الأبواب.dwg', 5, 5)
put('Download/عقد التوريد.bak', 900, 10); put('Download/setup.log', 900, 20)

#!/usr/bin/env python3
"""The mark of OWLSHARE, drawn by numbers: an eye with a lattice iris, and two steel plates chasing each other round it.
python3 design/mark.py    writes every form of it the project uses. Fewer, thicker members at small sizes."""
import math, os, subprocess, json
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RAMP = ['#141517', '#1F2225', '#31353A', '#474C52', '#646B72', '#848A92', '#A5ABB2', '#C8CCD1', '#ECEEF0']
C, R = 256, 150
LX, LY = math.cos(math.radians(60)), math.sin(math.radians(60))  # light comes from the upper left and lands on the lower right

def mix(a, b, t):
    a, b = ([int(h[i:i + 2], 16) for i in (1, 3, 5)] for h in (a, b)); return '#%02X%02X%02X' % tuple(round(x + (y - x) * t) for x, y in zip(a, b))
def ramp(t):
    t = max(0, min(1, t)) * 8; i = min(7, int(t)); return mix(RAMP[i], RAMP[i + 1], t - i)
def pt(r, a, x=C, y=C): return (x + r * math.cos(a), y + r * math.sin(a))
def line(p): return 'M' + 'L'.join('%.1f %.1f' % q for q in p) + 'Z'
def round_(r, x=C, y=C): return f'M{x - r:.1f} {y:.1f}a{r:.1f} {r:.1f} 0 1 0 {2 * r:.1f} 0a{r:.1f} {r:.1f} 0 1 0 {-2 * r:.1f} 0Z'
def lin(x1, y1, x2, y2, stops): return ('lin', x1, y1, x2, y2, stops)
def rad(x, y, r, stops): return ('rad', x, y, r, stops)
def lit(r, x=C, y=C): return lin(x - r * LX, y - r * LY, x + r * LX, y + r * LY, [(i / 8, ramp(i / 8)) for i in range(9)])

# A drawing is a list of (path, fill, stroke, width, turn).
def iris(n, k, rings, w=1.0):
    d = [(round_(R + 3), rad(C, C, R, [(0, '#0A0B0C'), (1, '#151618')]), None, 0, 0)]; step = 2 * math.pi / n
    def bar(p, q, a, b, ca, cb):
        l = math.hypot(q[0] - p[0], q[1] - p[1]); nx, ny = -(q[1] - p[1]) / l, (q[0] - p[0]) / l
        return line([(p[0] + nx * a / 2, p[1] + ny * a / 2), (q[0] + nx * b / 2, q[1] + ny * b / 2), (q[0] - nx * b / 2, q[1] - ny * b / 2), (p[0] - nx * a / 2, p[1] - ny * a / 2)]), (lin(*p, *q, [(0, ca), (1, cb)]) if ca != cb else ca), None, 0, 0
    for side in (-1, 1):
        for r0, r1 in zip(rings, rings[1:]):
            for i in range(n):
                p, q = pt(r0, i * step), pt(r1, i * step + side * 1.5 * step); m = 1 if side > 0 else .62
                c = [ramp((((z[0] - C) * LX + (z[1] - C) * LY) / R / 2 + .5) * m) for z in (p, q)]
                if side > 0: d.append(bar(p, q, r0 * k + r1 * .016, r1 * k + r1 * .016, '#0C0D0E', '#0C0D0E'))
                d.append(bar(p, q, r0 * k, r1 * k, *c))
    for r in rings[1:-1]: d.append((round_(r), None, lit(r), r * .036 * w, 0))
    return d
def pupil(r):
    a0, a1 = math.radians(197), math.radians(257)
    return [(round_(r * 1.06), None, lit(r), r * .19, 0), (round_(r), '#050506', None, 0, 0), (round_(r), rad(C + r * .35, C + r * .45, r * .8, [(0, '#26292D'), (1, '#050506')]), None, 0, 0),
            (line([pt(r * .72, a0 + (a1 - a0) * i / 14) for i in range(15)] + [pt(r * .48, a1 + (a0 - a1) * i / 14) for i in range(15)]), '#F6F7F8', None, 0, 0)]
def blade_paths(deep, slant):
    a0, a1, N, ri = math.radians(205), math.radians(398), 48, R + 3
    w = lambda t: deep * (1 - t) ** .85 + 3
    arc = lambda f: [pt(ri + w(i / N) * f, a0 + (a1 - a0) * i / N) for i in range(N + 1)]
    tip = pt(ri + w(0) * .46, a0 - math.radians(slant))
    return line([tip] + arc(1) + arc(.24)[::-1]), line([tip] + arc(.24) + arc(0)[::-1])
def blades(deep=76, slant=24):
    top, under = blade_paths(deep, slant); d = []
    for turn, face, edge in ((0, [(0, '#8E959D'), (.4, '#F6F7F8'), (1, '#C9CDD2')], '#33373C'), (180, [(0, '#4A4F55'), (.45, '#A5ABB2'), (1, '#7A8189')], '#E5E7EA')):
        d += [(top, None, '#0E0F10', 3, turn), (top, lin(60, 60, 440, 300, face), None, 0, turn), (under, edge, None, 0, turn)]
    return d
RINGS = [[R * 1.03, R * .7, R * .49, R * .38], [R * 1.03, R * .66, R * .4], [R * 1.03, R * .46]]
def mark(lod=0): return [iris(20, .044, RINGS[0]), iris(12, .0715, RINGS[1], 1.5), iris(9, .11, RINGS[2], 2.1)][lod] + pupil(R * (.36 if lod < 2 else .4)) + blades(*((76, 24) if lod < 2 else (84, 28)))
def plain(members=True):
    """One ink, for the notification bar and tinted icons."""
    W = '#FFFFFF'; d = []; top, under = blade_paths(86, 30)
    for turn in (0, 180): d.append((top, W, None, 0, turn))
    if members:
        for i in range(12): a = i * math.pi / 6; d.append(('M%.1f %.1fL%.1f %.1f' % (*pt(R * .96, a), *pt(R * .5, a + .5)), None, W, 11, 0)); d.append(('M%.1f %.1fL%.1f %.1f' % (*pt(R * .96, a), *pt(R * .5, a - .5)), None, W, 11, 0))
    a0, a1, r = math.radians(195), math.radians(262), R * (.4 if members else .55); q = [pt(r * .74, a0 + (a1 - a0) * i / 14) for i in range(15)] + [pt(r * .42, a1 + (a0 - a1) * i / 14) for i in range(15)]
    d.append((round_(r) + line(q), W, None, 0, 0)); return d

def svg(d, box=(0, 0, 512, 512), before='', scale=1):
    defs, body = [], []
    def paint(p):
        if not isinstance(p, tuple): return p or 'none'
        i = 'g%d' % len(defs); st = ''.join(f'<stop offset="{o:g}" stop-color="{c}"/>' for o, c in p[-1])
        defs.append((f'<linearGradient id="{i}" gradientUnits="userSpaceOnUse" x1="{p[1]:.1f}" y1="{p[2]:.1f}" x2="{p[3]:.1f}" y2="{p[4]:.1f}">{st}</linearGradient>') if p[0] == 'lin' else f'<radialGradient id="{i}" gradientUnits="userSpaceOnUse" cx="{p[1]:.1f}" cy="{p[2]:.1f}" r="{p[3]:.1f}">{st}</radialGradient>'); return f'url(#{i})'
    for path, fill, stroke, w, turn in d: body.append(f'<path d="{path}" fill="{paint(fill)}"' + (f' stroke="{paint(stroke)}" stroke-width="{w:.1f}"' if stroke else '') + (' fill-rule="evenodd"' if path.count('Z') > 1 else '') + (f' transform="rotate({turn} 256 256)"' if turn else '') + '/>')
    g = f'<g transform="translate({C * (1 - scale):.1f} {C * (1 - scale):.1f}) scale({scale})">' if scale != 1 else '<g>'
    return f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="{" ".join(map(str, box))}"><defs>{"".join(defs)}</defs>{before}{g}{"".join(body)}</g></svg>\n'
def droid(d, size, scale):
    """The same drawing as an Android vector, in a square of 512 with the mark scaled about its middle."""
    def attr(name, p):
        if p is None: return '', ''
        if not isinstance(p, tuple): return f' android:{name}="{p}"', ''
        pos = f'android:startX="{p[1]:.1f}" android:startY="{p[2]:.1f}" android:endX="{p[3]:.1f}" android:endY="{p[4]:.1f}" android:type="linear"' if p[0] == 'lin' else f'android:centerX="{p[1]:.1f}" android:centerY="{p[2]:.1f}" android:gradientRadius="{p[3]:.1f}" android:type="radial"'
        return '', f'<aapt:attr name="android:{name}"><gradient {pos}>' + ''.join(f'<item android:offset="{o:g}" android:color="{c}"/>' for o, c in p[-1]) + '</gradient></aapt:attr>'
    out = [f'<vector xmlns:android="http://schemas.android.com/apk/res/android" xmlns:aapt="http://schemas.android.com/aapt" android:width="{size}dp" android:height="{size}dp" android:viewportWidth="512" android:viewportHeight="512">\n<group android:pivotX="256" android:pivotY="256" android:scaleX="{scale}" android:scaleY="{scale}">']
    for path, fill, stroke, w, turn in d:
        a, x = attr('fillColor', fill); b, y = attr('strokeColor', stroke); t = f'<path android:pathData="{path}"{a}{b}' + (f' android:strokeWidth="{w:.1f}"' if stroke else '') + (' android:fillType="evenOdd"' if path.count('Z') > 1 else '') + (f'>{x}{y}</path>' if x or y else '/>')
        out.append(f'<group android:pivotX="256" android:pivotY="256" android:rotation="{turn}">{t}</group>' if turn else t)
    return '\n'.join(out) + '\n</group>\n</vector>\n'
def put(name, text):
    p = os.path.join(ROOT, name); os.makedirs(os.path.dirname(p), exist_ok=True); open(p, 'w', encoding='utf-8').write(text)

if __name__ == '__main__':
    back = '<defs><radialGradient id="k" gradientUnits="userSpaceOnUse" cx="180" cy="130" r="360"><stop offset="0" stop-color="#2A2D31"/><stop offset="1" stop-color="#0E0F10"/></radialGradient></defs>'
    tile = back + '<rect width="512" height="512" rx="118" fill="url(#k)"/>'
    put('design/owlshare_mark.svg', svg(mark())); put('design/owlshare_mark_small.svg', svg(mark(1))); put('design/owlshare_mark_tiny.svg', svg(mark(2))); put('design/owlshare_icon.svg', svg(mark(), before=tile, scale=.94))
    put('design/icon_small.svg', svg(mark(1), before=tile, scale=1.0)); put('design/icon_tiny.svg', svg(mark(2), before=tile, scale=1.1))
    # Sixteen to twenty-four dots leave no room for lattice: the plates, the dark and the gaze.
    put('design/icon_micro.svg', svg([(round_(R + 3), '#0B0C0D', None, 0, 0), (round_(R * .5), '#050506', '#C8CCD1', 26, 0), (round_(34, 232, 230), '#F6F7F8', None, 0, 0)] + blades(92, 28), before=tile, scale=1.1))
    put('design/live/owl.svg', svg(mark(1))); put('design/live/iris.svg', svg(iris(20, .044, RINGS[0]))); put('design/live/blades.svg', svg(blades())); put('design/live/pupil.svg', svg(pupil(R * .36), (190, 190, 132, 132)))
    put('android/res/drawable/ic_launcher_fg.xml', droid(mark(1), 108, .62)); put('android/res/drawable/ic_launcher_mono.xml', droid(plain(), 108, .62)); put('android/res/drawable/ic_notify.xml', droid(plain(False), 24, 1.08))

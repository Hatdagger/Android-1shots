"""Draws the iPod bodies. Usage: skins.py <output folder>
Writes <id>.skin (u32 width, u32 height, zlib RGB rows) and skins.txt (id, name, group in menu order).
All bodies share one layout, in the simulator's 350 x 591 units, drawn at twice that size."""
import os, random, struct, subprocess, sys, tempfile, zlib

W, H, SCALE = 350, 591, 2
CX, CY, R, HUB = 174, 437, 124, 45.5


def lin(i, *stops, x2=0, y2=1):
    n = len(stops) - 1
    return (f'<linearGradient id="{i}" x1="0" y1="0" x2="{x2}" y2="{y2}">'
            + ''.join(f'<stop offset="{k / n}" stop-color="{c}"/>' for k, c in enumerate(stops)) + '</linearGradient>')


def anodized(light, mid, dark):
    """Brushed metal: lighter in the middle, darker at the edges"""
    return lin('b', dark, mid, light, mid, dark, x2=1, y2=0)


def lines(step, color, opacity, width=1):
    return ''.join(f'<path d="M0 {y}H{W}" stroke="{color}" stroke-width="{width}" opacity="{opacity}"/>'
                   for y in range(0, H, step))


def stars():
    r = random.Random(7)
    return ''.join(f'<circle cx="{r.uniform(0, W):.1f}" cy="{r.uniform(0, H):.1f}" r="{r.choice([.5, .7, .9, 1.5]):.1f}" '
                   f'fill="#fff" opacity="{r.uniform(.35, 1):.2f}"/>' for _ in range(170))


def wood():
    r = random.Random(3)
    out = []
    for k in range(46):
        x = k * 8 + r.uniform(-3, 3)
        a, b = r.uniform(-9, 9), r.uniform(-9, 9)
        out.append(f'<path d="M{x:.1f} 0C{x + a:.1f} 200 {x + b:.1f} 400 {x + a / 2:.1f} {H}" fill="none" '
                   f'stroke="{r.choice(["#5b3417", "#6d411f", "#c08a55"])}" stroke-width="{r.uniform(.6, 2.6):.1f}" opacity=".45"/>')
    return ''.join(out)


def carbon():
    return ('<pattern id="p" width="12" height="12" patternUnits="userSpaceOnUse"><rect width="12" height="12" fill="#1b1c1f"/>'
            '<rect width="6" height="6" fill="#33353a"/><rect x="6" y="6" width="6" height="6" fill="#33353a"/>'
            '<path d="M0 3h6M6 9h6" stroke="#45484f" stroke-width="1"/></pattern>'
            f'<rect width="{W}" height="{H}" fill="url(#p)"/>')


def circuit():
    r = random.Random(11)
    out = [f'<rect x="24" y="268" width="302" height="306" rx="8" fill="#3f7d5c" opacity=".35"/>']
    for _ in range(34):
        x, y = r.randrange(30, 310, 8), r.randrange(274, 560, 8)
        dx, dy = r.choice([-32, -16, 16, 32]), r.choice([16, 24, 40])
        x2, y2 = min(max(x + dx, 28), 322), min(y + dy + abs(dx), 570)
        out.append(f'<path d="M{x} {y}V{y + dy}L{x2} {y2}" fill="none" stroke="#d9c7f5" stroke-width="1.4" opacity=".4"/>'
                   f'<circle cx="{x}" cy="{y}" r="2.6" fill="#e8d28a" opacity=".6"/>')
    for x, y, w, h in ((36, 280, 58, 34), (262, 284, 52, 28), (34, 528, 44, 34), (270, 530, 44, 32)):
        out.append(f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="2" fill="#241a38" opacity=".6"/>')
    return ''.join(out)


def sun():
    bars = ''.join(f'<rect x="0" y="{y}" width="{W}" height="{h}" fill="url(#b)"/>'
                   for y, h in ((452, 4), (476, 6), (502, 8), (530, 10)))
    return (lin('s', '#fff0a0', '#ff8a5c') + f'<circle cx="{CX}" cy="{CY}" r="152" fill="url(#s)" opacity=".85"/>' + bars)


def grid():
    out = [f'<path d="M0 {y}H{W}" stroke="#ff3fd0" stroke-width="1" opacity=".55"/>'
           for y in (300, 306, 315, 328, 346, 370, 402, 444, 498, 566)]
    out += [f'<path d="M{CX + k * 9} 298L{CX + k * 62} {H}" stroke="#ff3fd0" stroke-width="1" opacity=".55"/>'
            for k in range(-20, 21)]
    return ''.join(out)


def body(base, defs='', art='', wheel='#d6d6de', ink='#ffffff', hub=None, hub_edge='#00000030', wheel_edge='#00000018',
         bezel='#111111', edge='#00000040', wheel_opacity=1):
    hub = hub or base
    return f'''<svg xmlns="http://www.w3.org/2000/svg" width="{W * SCALE}" height="{H * SCALE}" viewBox="0 0 {W} {H}">
<defs>{defs}</defs><rect width="{W}" height="{H}" fill="{base}"/>{art}
<rect x=".5" y=".5" width="{W - 1}" height="{H - 1}" fill="none" stroke="{edge}"/>
<rect x="10" y="8" width="328" height="248" rx="5" fill="{bezel}"/>
<circle cx="{CX}" cy="{CY}" r="{R}" fill="{wheel}" fill-opacity="{wheel_opacity}" stroke="{wheel_edge}" stroke-width="1.5"/>
<circle cx="{CX}" cy="{CY}" r="{HUB}" fill="{hub}" stroke="{hub_edge}" stroke-width="1.5"/>
<g fill="{ink}"><text x="{CX}" y="343" text-anchor="middle" font-family="DejaVu Sans" font-weight="bold" font-size="15" letter-spacing="1">MENU</text>
<path d="M64 430v14h3v-14zM79 430l-11 7 11 7zM91 430l-11 7 11 7zM284 430v14h-3v-14zM269 430l11 7-11 7zM257 430l11 7-11 7z"/>
<path d="M160 527l13 8-13 8zM178 527h4v16h-4zM186 527h4v16h-4z"/></g></svg>'''


def metal(name, light, mid, dark):
    return name, 'Colors', body('url(#b)', anodized(light, mid, dark), lines(3, '#ffffff', .10), wheel='#f1f1f3',
                                ink='#a3a3ab', hub=mid)


SKINS = {
    'white': ('White', 'Colors', body('#f7f7f7')),
    'black': ('Black', 'Colors', body('#151516', wheel='#2b2b2e', ink='#e4e4e8', hub='#151516', hub_edge='#00000080',
                                      bezel='#000000', edge='#3a3a3d')),
    'silver': metal('Silver', '#e9eaed', '#cfd1d6', '#aeb1b8'),
    'red': metal('Red', '#e2484f', '#c9262f', '#97141c'),
    'pink': metal('Pink', '#f7b3cd', '#ee8db2', '#cf6a92'),
    'blue': metal('Blue', '#72b4e6', '#4595d2', '#2a6ea6'),
    'green': metal('Green', '#b5da7a', '#94c353', '#6d9a34'),
    'gold': metal('Gold', '#eed79a', '#dcbf74', '#b2934a'),
    'blackred': ('Black and red', 'Themes', body('#121213', wheel='#c4161f', ink='#ffffff', hub='#121213',
                                                 bezel='#000000', edge='#3a3a3d')),
    'handheld': ('Retro handheld', 'Themes', body(
        '#c9c6bd', art='<rect x="4" y="3" width="341" height="262" rx="10" fill="#5e6070"/>'
        '<path d="M14 281h210M14 288h210" stroke="#8e1f55" stroke-width="2"/><path d="M14 288h210" stroke="#2c2f7c" stroke-width="2"/>'
        + ''.join(f'<path d="M{262 + k * 13} 580l16-26" stroke="#a5a298" stroke-width="5" stroke-linecap="round"/>' for k in range(5)),
        wheel='#3b3b42', ink='#d8d6ce', hub='#9b2257', bezel='#23242b')),
    'purple': ('Clear purple', 'Themes', body('url(#b)', lin('b', '#8a62c9', '#6d45b0', '#573394', x2=1), circuit(),
                                             wheel='#4a2b82', ink='#e9defb', hub='#8a62c9', wheel_opacity=.88, bezel='#1d1230')),
    'wood': ('Wood', 'Themes', body('url(#b)', lin('b', '#9a6233', '#a86f3e', '#8a5429', x2=1, y2=0), wood(),
                                    wheel='#efe3cd', ink='#8a5a31', hub='#8a5429', bezel='#2a190c')),
    'carbon': ('Carbon fiber', 'Themes', body('#1b1c1f', art=carbon(), wheel='#0f1012', ink='#c9ccd2', hub='#2c2e33',
                                              hub_edge='#5b5e66', wheel_edge='#5b5e66', bezel='#000000')),
    'sunset': ('Sunset', 'Themes', body('url(#b)', lin('b', '#3b1c6b', '#a02c7d', '#f0625d', '#ffb05c'), sun(),
                                        wheel='#2a1450', ink='#ffe2b8', hub='#ff8a5c', wheel_opacity=.82, bezel='#160a2c')),
    'space': ('Night sky', 'Themes', body('url(#b)', lin('b', '#0a1030', '#1c2560', '#3a2c74', x2=.6), stars(),
                                          wheel='#0c1236', ink='#cfd8ff', hub='#f1ecd2', hub_edge='#ffffff60',
                                          wheel_edge='#8f9be0', wheel_opacity=.8, bezel='#04060f')),
    'neon': ('Neon grid', 'Themes', body('url(#b)', lin('b', '#12061f', '#240a45', '#12061f'), grid(), wheel='#0c0418',
                                         ink='#36f1ff', hub='#12061f', hub_edge='#36f1ff', wheel_edge='#36f1ff',
                                         bezel='#05010a', wheel_opacity=.94)),
}


def main(out):
    os.makedirs(out, exist_ok=True)
    with open(os.path.join(out, 'skins.txt'), 'w') as f:
        for i, (name, group, _) in SKINS.items():
            f.write(f'{i}\t{name}\t{group}\n')
    with tempfile.TemporaryDirectory() as tmp:
        for i, (_, _, svg) in SKINS.items():
            s, p = os.path.join(tmp, i + '.svg'), os.path.join(tmp, i + '.png')
            with open(s, 'w') as f:
                f.write(svg)
            subprocess.check_call(['rsvg-convert', s, '-o', p])
            rgb = subprocess.check_output(['convert', p, '-background', 'white', '-flatten', '-depth', '8', 'rgb:-'])
            w, h = W * SCALE, H * SCALE
            assert len(rgb) == w * h * 3, i
            with open(os.path.join(out, i + '.skin'), 'wb') as f:
                f.write(struct.pack('<II', w, h) + zlib.compress(rgb, 9))


main(sys.argv[1])

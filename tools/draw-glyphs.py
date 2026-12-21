"""Draw AndCode's monochromatic hierarchical duotone icon family.
Run with Python 3, Pillow and librsvg (rsvg-convert).
"""
from pathlib import Path
from subprocess import run
from io import BytesIO
import re
from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
RES = ROOT / 'app/src/main/res/drawable-nodpi'
SVG = ROOT / 'build/duotone/masters'
ink = 'currentColor'
FILL_OPACITY = '0.14'


def pen(d, w=1.75):
    return f'<path stroke="{ink}" stroke-width="{w}" d="{d}"/>'


def tint(d):
    return f'<path fill="{ink}" fill-opacity="{FILL_OPACITY}" stroke="none" d="{d}"/>'


def fill(d):
    return f'<path fill="{ink}" stroke="none" d="{d}"/>'


def dot(x, y, r):
    return f'<circle cx="{x}" cy="{y}" r="{r}" fill="{ink}" stroke="none"/>'


def ring(x, y, r, w=1.75):
    return f'<circle cx="{x}" cy="{y}" r="{r}" stroke="{ink}" stroke-width="{w}"/>'


def tint_ring(x, y, r):
    return f'<circle cx="{x}" cy="{y}" r="{r}" fill="{ink}" fill-opacity="{FILL_OPACITY}" stroke="none"/>'


def box(x, y, w, h, r=2.8, stroke=1.75):
    return f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="{r}" stroke="{ink}" stroke-width="{stroke}"/>'


def tint_box(x, y, w, h, r=2.8):
    return f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="{r}" fill="{ink}" fill-opacity="{FILL_OPACITY}" stroke="none"/>'


sheet_fill = tint('M13.5 2.8H7.1A2.6 2.6 0 0 0 4.5 5.4v13.2a2.6 2.6 0 0 0 2.6 2.6h9.8a2.6 2.6 0 0 0 2.6-2.6V8.8z')
sheet = sheet_fill + pen('M13.5 2.8H7.1A2.6 2.6 0 0 0 4.5 5.4v13.2a2.6 2.6 0 0 0 2.6 2.6h9.8a2.6 2.6 0 0 0 2.6-2.6V8.8zM13.5 3v4a1.8 1.8 0 0 0 1.8 1.8h4')

glyphs = {
    # Message controls: single-ink hierarchical duotone with crisp silhouettes.
    'message_rewind': pen('M8.5 4.5 3.2 9.7 8.5 15M3.7 9.7h10.6c4 0 6.3 2.1 6.3 5.5 0 2.9-2.1 4.8-5.2 4.8h-2.6', w=1.85),
    'message_fork': ''.join(tint_ring(x, y, 2.45) for x, y in [(6.5, 5.6), (6.5, 18.4), (17.5, 5.6)]) + pen('M6.5 8.2v7.6M6.6 15.8c0-6.1 10.9-1.9 10.9-7.6') + ''.join(ring(x, y, 2.45, w=1.7) for x, y in [(6.5, 5.6), (6.5, 18.4), (17.5, 5.6)]),
    'message_copy': tint_box(8.3, 8.3, 12.6, 12.6, 2.9) + box(8.3, 8.3, 12.6, 12.6, 2.9) + pen('M4.9 15.7A2.7 2.7 0 0 1 3.1 13V6a2.9 2.9 0 0 1 2.9-2.9h7a2.7 2.7 0 0 1 2.7 1.8'),
    'message_edit': tint('M3.1 20.9 4.5 15 15.7 3.8a2.5 2.5 0 0 1 3.6 0l.9.9a2.5 2.5 0 0 1 0 3.6L9 19.5z') + pen('M3.1 20.9 4.5 15 15.7 3.8a2.5 2.5 0 0 1 3.6 0l.9.9a2.5 2.5 0 0 1 0 3.6L9 19.5zM13.8 5.9l4.3 4.3M14.2 20.6h6.3'),
    'chat': tint('M4.8 16.2C3.5 15 2.9 13 2.9 11c0-4.7 3.8-8 9.1-8s9.1 3.3 9.1 8-3.8 8-9.1 8c-1.2 0-2.2-.1-3.3-.4L3.5 21z') + pen('M4.8 16.2C3.5 15 2.9 13 2.9 11c0-4.7 3.8-8 9.1-8s9.1 3.3 9.1 8-3.8 8-9.1 8c-1.2 0-2.2-.1-3.3-.4L3.5 21z') + pen('M8.8 11h6.4'),
    'new': tint_box(3.5, 3.5, 17, 17, 3.6) + pen('M12 3.5H7.1a3.6 3.6 0 0 0-3.6 3.6v9.8a3.6 3.6 0 0 0 3.6 3.6h9.8a3.6 3.6 0 0 0 3.6-3.6V12') + pen('M17.6 2.8v7.3M14 6.45h7.2', w=1.9),
    'attach': pen('M20.6 11.3 12.2 19.7a5.65 5.65 0 0 1-8-8l8-8a3.8 3.8 0 0 1 5.4 5.4l-8 8a1.92 1.92 0 0 1-2.7-2.7l7.2-7.2', w=1.7),
    'image': tint_box(2.9, 3.9, 18.2, 16.2, 3.5) + box(2.9, 3.9, 18.2, 16.2, 3.5) + pen('m3.5 16.8 4.7-4.7q1.3-1.3 2.6 0l3.6 3.6 2-2q1.1-1.1 2.2 0l2.3 2.3', w=1.6) + dot(15.7, 8.6, 1.5),
    'mobile': tint_box(3.6, 2.9, 12.4, 18.2, 2.6) + pen('M11 2.9H6.2a2.6 2.6 0 0 0-2.6 2.6v13a2.6 2.6 0 0 0 2.6 2.6h7.2a2.6 2.6 0 0 0 2.6-2.6V13M8.5 17.6h2.6') + pen('M15 3a7 7 0 0 1 6 6M14.6 6.9a3.5 3.5 0 0 1 2.5 2.5', w=1.7),
    'send': pen('M12 20V4M5.1 10.9 12 4l6.9 6.9', w=2.1),
    'stop': '<rect x="5.2" y="5.2" width="13.6" height="13.6" rx="3.4" fill="currentColor"/>',
    'activity': pen('M3 6.6 5 8.5 8.4 4.7M3 15.8l2 2 3.4-3.9M12.4 6.8H21M12.4 16h6.8', w=1.75),
    # Minimal geometric A mark with soft duotone secondary leg.
    'brand': fill('M2.6 19.3 9.7 4.8q.5-1.1 1.7-1.1h2.8L6.6 20.3H3.2q-1.1 0-.6-1z') + tint('M14.8 8.2 21.4 19.7q.3.6-.6.6H10.2l2-3.7h3.4L13 12z') + pen('M14.8 8.2 21.1 19.5q.3.6-.5.6H10.6l1.7-3.3h3.3L13 12z', w=1.4),
    'menu': tint_box(2.8, 4.2, 6.6, 15.6, 2.6) + box(2.8, 4.2, 18.4, 15.6, 3.4) + pen('M9.4 4.4v15M5.85 9h.5M5.85 12.4h.5', w=1.55),
    'home': tint('M3.7 11q0-1.5 1.1-2.4l5.6-4.9a2.4 2.4 0 0 1 3.2 0l5.6 4.9q1.1.9 1.1 2.4v7.4q0 2.2-2.3 2.2H6q-2.3 0-2.3-2.2z') + pen('M3.7 11q0-1.5 1.1-2.4l5.6-4.9a2.4 2.4 0 0 1 3.2 0l5.6 4.9q1.1.9 1.1 2.4v7.4q0 2.2-2.3 2.2H6q-2.3 0-2.3-2.2zM9.5 20.5v-4.4a2.5 2.5 0 0 1 5 0v4.4'),
    'workspace': tint_box(3.2, 3.2, 7, 7, 2.1) + tint_box(13.8, 13.8, 7, 7, 2.1) + box(3.2, 3.2, 7, 7, 2.1) + box(3.2, 13.8, 7, 7, 2.1) + box(13.8, 13.8, 7, 7, 2.1) + tint('M13 6.7 17.3 2.4 21.6 6.7 17.3 11z') + pen('M13 6.7 17.3 2.4 21.6 6.7 17.3 11z', w=1.65),
    'folder': tint('M3 10.6h18v6.3a2.7 2.7 0 0 1-2.7 2.7H5.7A2.7 2.7 0 0 1 3 16.9z') + pen('M3 7.1a2.7 2.7 0 0 1 2.7-2.7h3q.9 0 1.6.7L12 6.8h6.4A2.6 2.6 0 0 1 21 9.4v7.5a2.7 2.7 0 0 1-2.7 2.7H5.7A2.7 2.7 0 0 1 3 16.9zM3 10.6h18'),
    'phone': tint_box(5.5, 2.6, 13, 18.8, 3.1) + box(5.5, 2.6, 13, 18.8, 3.1) + pen('M10.2 17.9h3.6'),
    'file': sheet + pen('M8.5 13h7m-7 3.8h4.1', w=1.55),
    'pdf': sheet + pen('M8.1 17.4c2.2-2 3.7-4.6 3.7-6.7 0 3.2 2.1 5.1 4.1 5.1q-4.9-1.4-7.8 1.6z', w=1.5),
    'sheet': tint_box(3, 3.8, 18, 5.2, 2.2) + box(3, 3.8, 18, 16.4) + pen('M3 9h18M3 14.6h18M9.2 9v11.1', w=1.6) + pen('M6.5 6.4h4', w=1.45),
    'slides': tint_box(4.1, 4, 15.8, 12, 2) + pen('M2.6 4h18.8M4.1 4v10a2 2 0 0 0 2 2h11.8a2 2 0 0 0 2-2V4M12 16v4.7M8.5 20.7h7') + pen('M8.3 12.1 11 9.6l2.2 1.7 2.8-3.2', w=1.6),
    'code': pen('M7.5 7.3 2.8 12l4.7 4.7M16.5 7.3l4.7 4.7-4.7 4.7M14 4.1l-4 15.8', w=1.75),
    'archive': tint_box(2.7, 3.8, 18.6, 4.7, 1.45) + box(2.7, 3.8, 18.6, 4.7, 1.45) + pen('M4.4 8.6v9a2.6 2.6 0 0 0 2.6 2.6h10a2.6 2.6 0 0 0 2.6-2.6v-9M9.5 12.8h5'),
    'connect': pen('M10 8.5 14 4.5a3.9 3.9 0 0 1 5.5 5.5l-4 4M8.5 10l-4 4a3.9 3.9 0 0 0 5.5 5.5l4-4M8.8 15.2l6.4-6.4', w=1.8),
    'identity': tint_box(2.7, 4.7, 18.6, 14.6, 2.8) + box(2.7, 4.7, 18.6, 14.6) + ring(8.6, 10.3, 2.15, w=1.5) + pen('M5.5 16q3.1-3.8 6.2 0M14.3 10H18m-3.7 4h2.6', w=1.5),
    'prompt': tint('M6.2 4.1h11.6a3.1 3.1 0 0 1 3.1 3.1v7.2a3.1 3.1 0 0 1-3.1 3.1h-5.6L6.4 21v-3.5a3.3 3.3 0 0 1-3.3-3.3v-7A3.1 3.1 0 0 1 6.2 4.1z') + pen('M16.5 4.1h1.3a3.1 3.1 0 0 1 3.1 3.1v7.2a3.1 3.1 0 0 1-3.1 3.1h-5.6L6.4 21v-3.5a3.3 3.3 0 0 1-3.3-3.3v-7A3.1 3.1 0 0 1 6.2 4.1H8') + pen('M8.6 9h6.8M12 9v5M12 3v1.9', w=1.7),
    'context': tint('m12 2.9 9.3 4.7-9.3 4.6L2.7 7.6z') + pen('m12 2.9 9.3 4.7-9.3 4.6L2.7 7.6zM3 12.3l9 4.5 9-4.5M3 16.8l9 4.5 9-4.5', w=1.65),
    'spark': tint('M10 4.4Q11 12 17.8 13 11 14 10 21.3 9 14 2.5 13 9 12 10 4.4z') + pen('M10 4.4Q11 12 17.8 13 11 14 10 21.3 9 14 2.5 13 9 12 10 4.4z', w=1.65) + pen('M18 2.7v5.6M15.2 5.5h5.6', w=1.7),
    'terminal': tint_box(2.7, 4, 18.6, 16, 3.1) + box(2.7, 4, 18.6, 16, 3.1) + pen('M6.7 9 10 12l-3.3 3M12.7 15.2h4.6'),
    'diff': tint_box(3, 4.9, 18, 14.2, 2.2) + pen('M4.9 4.9H19a2 2 0 0 1 2 2v10.2a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V6.9a2 2 0 0 1 1.9-2zM5.8 12h3.8M14 12h4.6m-2.3-2.3v4.6', w=1.75),
    'target': tint_ring(11.8, 12.2, 4.5) + pen('M20.6 10.9a8.9 8.9 0 1 1-7.5-7.5M16.2 12.2a4.5 4.5 0 1 1-4.4-4.4') + pen('M11.7 12.3 20.8 3.2M17.5 3.2v3.3h3.3', w=1.75),
    'search': tint_ring(10.4, 10.4, 7.15) + ring(10.4, 10.4, 7.15, w=1.8) + pen('M15.6 15.6 21 21', w=1.95),
    'diagnostics': pen('M2.7 12.8h4.4L10 4.6l4.1 14.8 2.9-9.1 1.1 2.5h3.2', w=1.85),
    'settings': tint_ring(9.5, 7, 3) + tint_ring(14.5, 17, 3) + pen('M3.3 7h3.2m6 0h8.2M3.3 17h8.2m6 0h3.2') + ring(9.5, 7, 3) + ring(14.5, 17, 3),
    'palette': tint('M12 3c-5.2 0-9.2 4.1-9.2 9.1S7 21 11 21q3.2 0 2-2.7c-.9-2 .4-3.3 2.6-3.3h1.2q4.4 0 4.4-4C21.2 6.4 17.1 3 12 3z') + pen('M12 3c-5.2 0-9.2 4.1-9.2 9.1S7 21 11 21q3.2 0 2-2.7c-.9-2 .4-3.3 2.6-3.3h1.2q4.4 0 4.4-4C21.2 6.4 17.1 3 12 3z') + dot(7, 11.9, 1.2) + dot(10, 7.6, 1.25) + dot(15.4, 8.1, 1.25),
    'play': tint('M6.5 5.2q0-2.2 2-1.1l11 6.7q2 1.2 0 2.4l-11 6.7q-2 1.1-2-1.1z') + pen('M6.5 5.2q0-2.2 2-1.1l11 6.7q2 1.2 0 2.4l-11 6.7q-2 1.1-2-1.1z', w=1.85),
    'video': tint_box(2.7, 5.2, 12.4, 13.6, 2.9) + box(2.7, 5.2, 12.4, 13.6, 2.9) + pen('M15.3 10.1 20 7q1.2-.7 1.2.6v8.8q0 1.3-1.2.6l-4.7-3.1'),
    'import': pen('M12 3v12m-4.5-4.4 4.5 4.5 4.5-4.5M3.6 15.9v2.2a2.4 2.4 0 0 0 2.4 2.4h12a2.4 2.4 0 0 0 2.4-2.4v-2.2', w=1.75),
    'trash': tint('M5.6 7l.9 12q.2 2 2.2 2h6.6q2 0 2.2-2l.9-12z') + pen('M3.5 6.6h17M9 6.3V4.8q0-1.8 1.8-1.8h2.4Q15 3 15 4.8v1.5M5.6 7l.9 12q.2 2 2.2 2h6.6q2 0 2.2-2l.9-12M10 10.8l.3 6m3.7-6-.3 6', w=1.65),
    'more': ''.join(dot(x, 12, 1.55) for x in [4.9, 12, 19.1]),
    'check': pen('M3.8 12.4 9.3 18 20.2 6.4', w=2.0),
    'back': pen('M10.7 5 3.7 12l7 7M4.2 12h16.1', w=1.9),
    'forward': pen('M8.6 5.4 15.2 12l-6.6 6.6', w=2.0),
    'up': pen('M5.4 15.3 12 8.7l6.6 6.6', w=2.0),
    'down': pen('M5.4 8.7 12 15.3l6.6-6.6', w=2.0),
    'close': pen('M5.8 5.8l12.4 12.4M5.8 18.2 18.2 5.8', w=1.9),
}


def draw(mode, base):
    dest = SVG / mode
    dest.mkdir(parents=True, exist_ok=True)
    rasters = {}
    for key, body in glyphs.items():
        body = body.replace(ink, base)
        svg = (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" width="24" height="24" '
               f'fill="none" stroke-linecap="round" stroke-linejoin="round">{body}</svg>\n')
        (dest / f'{key}.svg').write_text(svg)
        src = run(['rsvg-convert', '-w', '1024', '-h', '1024'], input=svg.encode(), capture_output=True, check=True)
        im = Image.open(BytesIO(src.stdout)).convert('RGBA').resize((256, 256), Image.Resampling.LANCZOS)
        # Single-ink hierarchical duotone: keep pure RGB everywhere and use alpha for stroke + 14% fill depth.
        mask = im.getchannel('A')
        im = Image.new('RGBA', im.size, base)
        im.putalpha(mask)
        x, y, u, v = mask.getbbox()
        assert min(x, y, 256 - u, 256 - v) >= 10, (key, x, y, u, v)
        rasters[key] = im
    return rasters


if __name__ == '__main__':
    table = (ROOT / 'app/src/main/java/dev/andcode/workbench/IconAssets.kt').read_text()
    assert len(glyphs) == 47
    for mode in ('light', 'dark'):
        assert set(re.findall(f'R.drawable.and_{mode}_(\\w+)', table)) == set(glyphs)
    themes = {
        'light': draw('light', '#2B2A27'),
        'dark': draw('dark', '#E6E4DD'),
    }
    for mode, rasters in themes.items():
        for key, im in rasters.items():
            im.save(RES / f'and_{mode}_{key}.png', optimize=True)
    print('Rendered 47 × 2 monochromatic hierarchical duotone icons.')

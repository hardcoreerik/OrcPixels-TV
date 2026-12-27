
"""Build OrcPixels TV standalone assets (OPXA loop files + index) from the PC Python code (read-only use).

Seamless rule: every loop is checked two ways
  * exact: the frame after the last one (i = n, computed without the modulo) equals frame 0
  * loopmetric: orcpixels.loopmetric (the PC's own seamless metric, tools/loopcheck.py)
Four TV-native renderers are not seamless on the PC (matrix, fireplace, solar_horizon, rain_window);
the TV build uses the drop-in seamless versions below (same look, motion that wraps exactly).
"""
import sys, os, json, struct, zlib, types, math

# Presets to leave out of the bundle (personal or private content) are listed in an optional,
# gitignored local file so their ids never land in the public repo. Format: a JSON list of ids,
# or an object {id: reason}. Path: tools/excluded_presets.local.json or $ORCPIXELS_EXCLUDE_FILE.
# With no file, nothing extra is excluded.
EXCLUDE_FILE = os.environ.get('ORCPIXELS_EXCLUDE_FILE') or os.path.join(
    os.path.dirname(os.path.abspath(__file__)), 'excluded_presets.local.json')

def load_excludes(path):
    if not path or not os.path.exists(path): return {}
    d = json.load(open(path, encoding='utf-8'))
    if isinstance(d, list): return {str(x): 'excluded (local list)' for x in d}
    if isinstance(d, dict): return {str(k): str(v) for k, v in d.items()}
    raise SystemExit(f'{path}: expected a JSON list or object')

def filter_names(names, exclude):
    return [n for n in names if n not in exclude]

if len(sys.argv) > 1 and sys.argv[1] == '--selftest':
    import tempfile
    with tempfile.TemporaryDirectory() as td:
        assert load_excludes(os.path.join(td, 'missing.json')) == {}
        p = os.path.join(td, 'x.json'); json.dump(['p_fake_private'], open(p, 'w'))
        ex = load_excludes(p)
        assert filter_names(['p_amb_plasma', 'p_fake_private'], ex) == ['p_amb_plasma']
        json.dump({'p_fake_private': 'why'}, open(p, 'w'))
        assert 'p_fake_private' in load_excludes(p)
    print('selftest ok'); sys.exit(0)
# Usage: python tools/build_standalone_assets.py <OrcPixels checkout> <assets out dir> <golden out dir>
SRC = sys.argv.pop(1)
sys.path.insert(0, SRC)
class _M(types.ModuleType):
    def __getattr__(s, n): return _M(n)
try:
    import bleak  # noqa: F401  (only needed by the PC app; the renderers never touch BLE)
except ImportError:
    _b = _M('bleak'); _b.BleakClient = type('BleakClient', (), {}); _b.BleakScanner = type('BleakScanner', (), {})
    sys.modules['bleak'] = _b
    for m in ['bleak.exc','bleak.backends','bleak.backends.device','bleak.backends.scanner']: sys.modules[m]=_M(m)
from PIL import Image, ImageDraw, ImageChops
from orcpixels import presets as PR, render as R, fit as FIT, loopmetric as LM
from orcpixels import tv_native_presets as T, scenes as SC, tv_presets as TP

OUT = sys.argv[1]
EXCLUDE = load_excludes(EXCLUDE_FILE)
GOLD = sys.argv[2]
TV_SIZES = [(128,72),(160,90),(192,108)]
os.makedirs(OUT + '/presets', exist_ok=True); os.makedirs(OUT + '/loops', exist_ok=True); os.makedirs(GOLD, exist_ok=True)

# ---- seamless TV versions of the 4 PC renderers that jump at the loop point
_clamp = T._clamp
def _phase_exact(i, n): return 2.0 * math.pi * i / max(1, n)

def matrix_fixed(w, h, i, n):
    im = Image.new("RGB", (w, h), (1, 5, 2)); px = im.load()
    cols = max(16, w // 3)
    for c in range(cols):
        x = min(w - 1, int(c * w / cols)); speed = 1 + (c % 3); trail = 10 + (c * 5) % 14
        period = h + trail
        head = int((c * 19 + (i * speed * period) // max(1, n)) % period)   # speed whole trips per loop
        for k in range(trail):
            y = head - k
            if 0 <= y < h:
                if k == 0: col = (210, 255, 220)
                else:
                    fade = max(0.0, 1.0 - k / trail); col = (int(15 * fade), int(235 * fade), int(75 * fade))
                px[x, y] = col
                if x + 1 < w and k % 2 == 0: px[x + 1, y] = (col[0] // 2, col[1] // 2, col[2] // 2)
    return im

def fireplace_fixed(w, h, i, n):
    im = Image.new("RGB", (w, h), (6, 2, 2)); px = im.load(); ph = _phase_exact(i, n)
    for y in range(h):
        ny = 1.0 - y / max(1, h)
        for x in range(w):
            nx = x / max(1, w)
            wave = math.sin(nx * 16.0 + ph) * 0.12 + math.sin(nx * 29.0 - ph * 2.0) * 0.08
            heat = max(0.0, (1.05 - ny * 1.15 + wave) * (0.78 + 0.22 * math.sin(nx * math.pi)))
            if heat < 0.15: continue
            px[x, y] = (_clamp(min(1.0, heat * 1.6) * 255), _clamp(max(0.0, heat - 0.22) * 240), _clamp(max(0.0, heat - 0.68) * 190))
    d = ImageDraw.Draw(im); rise = max(10, int(h * 0.85))
    for s in range(18):
        sx = int((s * 23 + round(2.5 * math.sin(ph + s * 0.7))) % w)         # sway instead of drift
        sy = int(h - ((s * 11 + (i * rise) // max(1, n)) % rise))             # one full rise per loop
        d.point((sx, sy), fill=(255, 220, 110))
    d.rectangle((int(w * 0.15), h - 4, int(w * 0.85), h - 1), fill=(48, 22, 10))
    return im

def solar_fixed(w, h, i, n):
    im = Image.new("RGB", (w, h), (2, 3, 8)); d = ImageDraw.Draw(im); ph = _phase_exact(i, n)
    for s in range(24):
        d.point(((s * 41 + 9) % w, (s * 17 + 3) % max(4, int(h * 0.5))), fill=(130, 145, 175))
    u = 0.5 - 0.5 * math.cos(ph)                                              # sun glides out and back
    sx = int(w * (0.25 + 0.5 * u)); sy = int(h * 0.44 - math.sin(math.pi * u) * h * 0.14)
    d.ellipse((sx - 9, sy - 9, sx + 9, sy + 9), fill=(255, 210, 95)); d.ellipse((sx - 5, sy - 5, sx + 5, sy + 5), fill=(255, 250, 220))
    er = int(w * 1.15); ecx, ecy = w // 2, h + er - int(h * 0.34)
    d.ellipse((ecx - er - 2, ecy - er - 2, ecx + er + 2, ecy + er + 2), fill=(32, 130, 245))
    d.ellipse((ecx - er, ecy - er, ecx + er, ecy + er), fill=(6, 18, 42))
    ox = int(w * 0.2 + (i * w) // max(1, n)) % w                              # satellite wraps the full width
    oy = int(h * 0.22 + math.sin(ph) * 4)
    d.line((ox - 3, oy, ox + 3, oy), fill=(180, 230, 255)); d.point((ox, oy), fill=(255, 255, 255))
    return im

def rain_fixed(w, h, i, n):
    im = Image.new("RGB", (w, h), (7, 9, 16)); d = ImageDraw.Draw(im)
    for bx, by, br, col in [(0.18, 0.32, 8, (85, 36, 18)), (0.38, 0.58, 10, (18, 65, 82)), (0.64, 0.28, 7, (78, 22, 68)), (0.82, 0.55, 9, (92, 62, 18))]:
        cx, cy = int(w * bx), int(h * by); d.ellipse((cx - br, cy - br, cx + br, cy + br), fill=col)
    for r in range(56):
        fall = (i * h * (1 + r % 2)) // max(1, n)                              # 1 or 2 screen heights per loop
        rx = (r * 31) % w                                                       # fixed lanes (a drift would not wrap)
        ry = (r * 19 + fall) % h
        ln = 4 + (r % 4); col = (95, 195, 255) if r % 3 else (175, 230, 255)
        # draw the streak unwrapped, plus a copy shifted by one screen where it runs off the
        # bottom or left edge, so a drop crossing an edge never becomes a full-screen line
        for ox in ((0, w) if rx - 2 < 0 else (0,)):
            for oy in ((0, -h) if ry + ln >= h else (0,)):
                d.line((rx + ox, ry + oy, rx - 2 + ox, ry + ln + oy), fill=col)
    return im

FIXED = {'tv_16x9_matrix': matrix_fixed, 'tv_16x9_fireplace': fireplace_fixed,
         'tv_16x9_solar_horizon': solar_fixed, 'tv_16x9_rain_window': rain_fixed}
T._phase = _phase_exact            # exact check: no modulo, so frame n is the true next frame
RENDER = dict(T._RENDERERS); RENDER.update(FIXED)

def opxa(frames, durs):
    w, h = frames[0].size
    rgb = [f.convert('RGB').tobytes() for f in frames]
    cols = {}
    for b in rgb:
        for i in range(0, len(b), 3):
            c = b[i:i+3]
            if c not in cols:
                cols[c] = len(cols)
                if len(cols) > 256: break
        if len(cols) > 256: break
    hdr = b'OPXA' + struct.pack('<BHHH', 1, w, h, len(frames)) + b''.join(struct.pack('<H', max(20, min(65535, int(d)))) for d in durs)
    if len(cols) <= 256:
        idx = bytearray()
        for b in rgb: idx += bytes(cols[b[i:i+3]] for i in range(0, len(b), 3))
        return hdr + struct.pack('<H', len(cols)) + b''.join(cols.keys()) + zlib.compress(bytes(idx), 9)
    return hdr + struct.pack('<H', 0) + zlib.compress(b''.join(rgb), 9)

def _d(a, b):
    x = ImageChops.difference(a, b).tobytes(); return sum(x) / len(x)
def join(after_last, first, second):
    # frame n (the one after the last) must equal frame 0: exact, or off by float rounding only
    # (< 15 % of one normal frame step)
    seam, step = _d(after_last, first), _d(second, first)
    return {'ok': seam == 0 or seam <= 0.15 * max(step, 1e-9), 'seam': round(seam, 4), 'step': round(step, 4)}

def metric(frames):
    if len(frames) < 2: return {'ok': True, 'frames': len(frames), 'still': True}
    return LM.loop_metric_frames([f.convert('RGB') for f in frames])

def master(name, size):
    meta = PR.get(name, size); path = PR.file_path(meta)
    if meta.get('kind') == 'gif':
        fr, d = R.gif_frames(path.read_bytes())
        return meta, [FIT.fit(f.convert('RGB'), *size) for f in fr], [max(60, int(x or 80)) for x in d]
    return meta, [FIT.fit(Image.open(path).convert('RGB'), *size)], [1000]

index = {'schema': 1, 'presets': [], 'loops': []}
report = {'presets': {}, 'loops': {}, 'exact': {}, 'excluded_count': len(EXCLUDE)}
names = sorted({m['name'] for m in PR.list_presets((64,64))} | {m['name'] for m in PR.list_presets((64,16))})
names = [n for n in names if not T.is_native_tv_preset(n)]
report['total_presets'] = len(names)
for n in filter_names(names, EXCLUDE):
    ent = {'id': n}
    for size, tag in (((64,64),'64x64'), ((64,16),'64x16')):
        meta, fr, d = master(n, size)
        open(f"{OUT}/presets/{n}.{tag}.opx", 'wb').write(opxa(fr, d))
        ent.setdefault('title', str(meta.get('title') or n).strip())
        ent.setdefault('family', str(meta.get('family') or 'preset'))
        report['presets'][f'{n}.{tag}'] = metric(fr)
    index['presets'].append(ent)

def add_loop(lid, title, kind, render, exact):
    ent = {'id': lid, 'title': title, 'kind': kind, 'sizes': []}
    for (w,h) in TV_SIZES:
        fr, d = render(w, h)
        open(f"{OUT}/loops/{lid}.{w}x{h}.opx", 'wb').write(opxa(fr, d))
        ent['sizes'].append(f'{w}x{h}'); ent['frames'] = len(fr); ent['loop_ms'] = int(sum(d))
        report['loops'][f'{lid}.{w}x{h}'] = metric(fr)
        report['exact'][f'{lid}.{w}x{h}'] = exact(w, h, len(fr))
    index['loops'].append(ent)

def native_render(lid):
    spec = T.TV_NATIVE_PRESETS[lid]; fn = RENDER[lid]; n = int(spec['frames'])
    return (lambda w, h: ([fn(w, h, i, n) for i in range(n)], [int(spec['frame_ms'])] * n),
            lambda w, h, nn: join(fn(w, h, n, n), fn(w, h, 0, n), fn(w, h, 1, n)))

for lid, meta in T.TV_NATIVE_PRESETS.items():
    r, ex = native_render(lid)
    add_loop(lid, meta['title'], 'tv_native', r, ex)

SKIP_SCENES = {'adaptive_clock': 'a clock frozen into a loop file would show the wrong time; the TV has live clock screens'}
report['skipped_scenes'] = SKIP_SCENES
def scene_exact(sid):
    def ex(w, h, nn):
        sc = SC.SCENES[sid]; ctx = SC.Ctx(w, h, 1767000000.0); n = sc.loop(ctx)
        a = Image.new('RGB', (w, h)); sc.draw(ctx, a, 0, n); b = Image.new('RGB', (w, h)); sc.draw(ctx, b, n, n)
        c = Image.new('RGB', (w, h)); sc.draw(ctx, c, 1, n)
        return join(b, a, c)
    return ex
for sid, sc in SC.SCENES.items():
    if sid in SKIP_SCENES: continue
    add_loop(sid, getattr(sc, 'title', sid), 'scene', lambda w,h,sid=sid: SC.frames(sid, w, h, 1767000000.0), scene_exact(sid))

# goldens for the Kotlin card-composer parity test (PC compose_tv_card, progress 0.5)
for n in ('p_orco_marquee', 'orcsdr_style10', 'p_amb_plasma'):
    _, f64, _ = master(n, (64,64)); _, f16, _ = master(n, (64,16))
    meta = PR.get(n, (64,64)); title = str(meta.get('title') or n).strip(); fam = str(meta.get('family') or 'preset').upper()
    for (w,h) in TV_SIZES:
        img = TP.compose_tv_card(f64[1 % len(f64)], f16[1 % len(f16)], title, fam, (w,h), 0.5)
        open(f"{GOLD}/card_{n}_{w}x{h}.rgb", 'wb').write(img.tobytes())

json.dump(index, open(OUT + '/index.json', 'w'), indent=1)
json.dump(report, open(os.path.join(GOLD, '..', 'seam_report.json'), 'w'), indent=1, default=str)
badm = [k for k,v in {**report['presets'], **report['loops']}.items() if not v.get('ok', True)]
bade = [k for k,v in report['exact'].items() if not v['ok']]
print('presets', len(index['presets']), 'of', len(names), 'loops', len(index['loops']), 'metric fails', badm, 'exact not-true', bade)

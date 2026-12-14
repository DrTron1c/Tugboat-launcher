"""Builds the Tugboat touch HUD assets from the user's art.

Inputs (1536x1024 RGB, painted checkerboards, no real alpha):
  1_standard.png          separate controls on a dark background (Standard HUD)
  2_frame.png             frame, buttons up, stick wells empty (Frame HUD base)
  3_pressed.png           frame, buttons down, sticks in (stick sprite source)
  4_pressed_nosticks.png  frame, buttons down, no sticks (pressed overlays)
  5_dpad_up.png           D-pad with Up pressed (rotated for the other directions)
Output: out/tugboat_skin/*.webp + skin.json, previews in preview/.
"""
import json, os
import cv2
import numpy as np

OUT = 'out/tugboat_skin'
os.makedirs(OUT, exist_ok=True)
os.makedirs('preview', exist_ok=True)

img1 = cv2.imread('1_standard.png')
img2 = cv2.imread('2_frame.png')
img3 = cv2.imread('3_pressed.png')
img4 = cv2.imread('4_pressed_nosticks.png')
img5 = cv2.imread('5_dpad_up.png')
H, W = img2.shape[:2]


def save_rgba(name, bgra, q=92):
    cv2.imwrite(os.path.join(OUT, name), bgra, [cv2.IMWRITE_WEBP_QUALITY, q])


def checker_mask(img, seeds):
    """Painted transparency: light, grey pixels connected to the seeds."""
    b, g, r = [img[..., i].astype(int) for i in range(3)]
    mx = np.maximum(np.maximum(r, g), b)
    mn = np.minimum(np.minimum(r, g), b)
    cand = ((mx - mn) < 26) & (mx > 175)
    cand = cand.astype(np.uint8)
    n, lab = cv2.connectedComponents(cand, connectivity=4)
    keep = set(lab[y, x] for (x, y) in seeds if cand[y, x])
    keep.discard(0)
    m = np.isin(lab, list(keep)).astype(np.uint8)
    # fill specks (faint watermark strokes) inside the region
    m = cv2.morphologyEx(m, cv2.MORPH_CLOSE, np.ones((9, 9), np.uint8))
    cnts, _ = cv2.findContours(m, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_NONE)
    filled = np.zeros_like(m)
    cv2.drawContours(filled, cnts, -1, 1, thickness=cv2.FILLED)
    return filled


def alpha_from_hole(hole, grow=2):
    """Alpha 0 in the hole, feathered over ~2 px at the frame's inner outline."""
    hole = cv2.dilate(hole, np.ones((3, 3), np.uint8), iterations=grow)
    a = (1 - hole).astype(np.float32)
    a = cv2.GaussianBlur(a, (5, 5), 1.0)
    return np.clip(a * 255, 0, 255).astype(np.uint8)


# ---------------------------------------------------------------- frame base (2)
hole = checker_mask(img2, [(W // 2, H // 2), (W // 2, 300), (W // 2, 800), (500, H // 2), (1050, H // 2)])
ys, xs = np.nonzero(hole)
game = [int(xs.min()), int(ys.min()), int(xs.max() + 1), int(ys.max() + 1)]
frame = cv2.cvtColor(img2, cv2.COLOR_BGR2BGRA)
frame[..., 3] = alpha_from_hole(hole)
save_rgba('frame.webp', frame)
print('game window', game, 'aspect %.3f' % ((game[2] - game[0]) / (game[3] - game[1])))


def blob(img, seed, tol, rx=140, ry=80):
    """Button fill around seed (inside its dark outline) -> bbox, centre.
    Works in a window round the seed; dark outline pixels are walls."""
    x0w, y0w = max(0, seed[0] - rx), max(0, seed[1] - ry)
    roi = img[y0w:seed[1] + ry, x0w:seed[0] + rx]
    lum = roi.astype(int).sum(axis=2)
    walls = (lum < 200).astype(np.uint8)          # black outline and lettering
    walls = cv2.dilate(walls, np.ones((3, 3), np.uint8))
    ref = roi[seed[1] - y0w, seed[0] - x0w].astype(int)
    near = (np.abs(roi.astype(int) - ref).max(axis=2) < tol).astype(np.uint8)
    region = (near & (1 - walls)).astype(np.uint8)
    n, lab = cv2.connectedComponents(region, connectivity=4)
    k = lab[seed[1] - y0w, seed[0] - x0w]
    m = (lab == k).astype(np.uint8)
    m = cv2.morphologyEx(m, cv2.MORPH_CLOSE, np.ones((25, 25), np.uint8))
    ys, xs = np.nonzero(m)
    return ([int(xs.min() + x0w), int(ys.min() + y0w), int(xs.max() + 1 + x0w), int(ys.max() + 1 + y0w)],
            [float(xs.mean() + x0w), float(ys.mean() + y0w)])


def yellow_blob(img, seed):
    b, g, r = [img[..., i].astype(int) for i in range(3)]
    yl = ((r > 150) & (g > 100) & (b < 110) & (r - b > 100)).astype(np.uint8)
    yl = cv2.morphologyEx(yl, cv2.MORPH_CLOSE, np.ones((5, 5), np.uint8))
    n, lab, st, ce = cv2.connectedComponentsWithStats(yl, 8)
    k = lab[seed[1], seed[0]]
    if k == 0:  # nearest component
        d = [((ce[i][0] - seed[0]) ** 2 + (ce[i][1] - seed[1]) ** 2, i) for i in range(1, n) if st[i][4] > 800]
        k = min(d)[1]
    x, y, w, h, _ = st[k]
    return [int(x), int(y), int(x + w), int(y + h)], [float(ce[k][0]), float(ce[k][1])]


# ---------------------------------------------------------------- buttons
# name, binding, seed in image 2, seed in image 4, kind
BUTTONS = [
    ('lb', 'GAMEPAD_BUTTON_L1', (198, 104), (199, 129), 'yellow'),
    ('lt', 'GAMEPAD_BUTTON_L2', (195, 222), (195, 240), 'pink'),
    ('view', 'GAMEPAD_BUTTON_SELECT', (395, 105), (383, 130), 'yellow'),
    ('menu', 'GAMEPAD_BUTTON_START', (1152, 100), (1152, 136), 'yellow'),
    ('rb', 'GAMEPAD_BUTTON_R1', (1339, 104), (1331, 131), 'yellow'),
    ('rt', 'GAMEPAD_BUTTON_R2', (1340, 222), (1338, 240), 'pink'),
    ('y', 'GAMEPAD_BUTTON_Y', (1326, 340), (1321, 360), 'yellow'),
    ('x', 'GAMEPAD_BUTTON_X', (1235, 425), (1236, 440), 'yellow'),
    ('b', 'GAMEPAD_BUTTON_B', (1415, 425), (1402, 440), 'yellow'),
    ('a', 'GAMEPAD_BUTTON_A', (1325, 535), (1321, 545), 'yellow'),
]


def find(img, seed, kind):
    if kind == 'yellow':
        return yellow_blob(img, seed)
    return blob(img, seed, 28)


def safe_crop(img, x0, y0, w, h):
    pad = cv2.copyMakeBorder(img, 300, 300, 300, 300, cv2.BORDER_REFLECT)
    return pad[y0 + 300:y0 + 300 + h, x0 + 300:x0 + 300 + w]


def feather_patch(w, h, inner=0.78):
    """Superellipse alpha: solid in the middle, fading to 0 at the patch edge."""
    yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)
    nx = (xx + 0.5 - w / 2) / (w / 2)
    ny = (yy + 0.5 - h / 2) / (h / 2)
    d = (np.abs(nx) ** 4 + np.abs(ny) ** 4) ** 0.25
    a = np.clip((1.0 - d) / (1.0 - inner), 0, 1)
    a = a * a * (3 - 2 * a)
    return (a * 255).astype(np.uint8)


layout = {'size': [W, H], 'game': game, 'frame': {'buttons': [], 'sticks': [], 'dpad': None}, 'standard': {}}
for name, binding, s2, s4, kind in BUTTONS:
    bb2, c2 = find(img2, s2, kind)
    bb4, c4 = find(img4, s4, kind)
    if name == 'view':  # the pressed View button is too dark for the yellow test; it sits 15 px lower like Menu
        c4 = [c2[0], c2[1] + 15]
    w = bb2[2] - bb2[0]
    h = bb2[3] - bb2[1]
    m = 18
    pw, ph = w + 2 * m, h + 2 * m
    # pressed patch from image 4, centred on the pressed button
    x0 = int(round(c4[0] - pw / 2)); y0 = int(round(c4[1] - ph / 2))
    patch = cv2.cvtColor(safe_crop(img4, x0, y0, pw, ph), cv2.COLOR_BGR2BGRA)
    patch[..., 3] = feather_patch(pw, ph)
    save_rgba('pressed_%s.webp' % name, patch)
    dx = int(round(c2[0] - pw / 2)); dy = int(round(c2[1] - ph / 2))
    layout['frame']['buttons'].append({
        'id': name, 'binding': binding,
        'hit': [bb2[0] - 14, bb2[1] - 14, bb2[2] + 14, bb2[3] + 14],
        'pressed': 'pressed_%s.webp' % name, 'pressedAt': [dx, dy, dx + pw, dy + ph]})
    print('%-5s up %s c(%.0f,%.0f)  down %s c(%.0f,%.0f)' % (name, bb2, c2[0], c2[1], bb4, c4[0], c4[1]))

# ---------------------------------------------------------------- D-pad (5)
bbd, cd = yellow_blob(img2, (212, 439))
hole5 = checker_mask(img5, [(5, 5), (img5.shape[1] - 6, 5), (5, img5.shape[0] - 6), (img5.shape[1] - 6, img5.shape[0] - 6)])
d5 = cv2.cvtColor(img5, cv2.COLOR_BGR2BGRA)
bb5, c5 = yellow_blob(img5, (img5.shape[1] // 2, img5.shape[0] // 2))
# keep only the pressed cross and its dark outline/inner shadow, not the pink rim:
# the frame's own socket stays around it
b_, g_, r_ = [img5[..., i].astype(int) for i in range(3)]
cross = ((r_ > 150) & (g_ > 90) & (b_ < 110) & (r_ - b_ > 90)).astype(np.uint8)
cross = cv2.morphologyEx(cross, cv2.MORPH_CLOSE, np.ones((41, 41), np.uint8))
cnts, _ = cv2.findContours(cross, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_NONE)
cnts = [max(cnts, key=cv2.contourArea)]
cm = np.zeros_like(cross)
cv2.drawContours(cm, cnts, -1, 1, thickness=cv2.FILLED)
cross_only = cm.copy()
cm = cv2.dilate(cm, cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (45, 45)))
a5 = cv2.GaussianBlur(cm.astype(np.float32), (31, 31), 8)
d5[..., 3] = (np.clip(a5, 0, 1) * 255).astype(np.uint8)
cys, cxs = np.nonzero(cross_only)
bb5 = [int(cxs.min()), int(cys.min()), int(cxs.max() + 1), int(cys.max() + 1)]
c5 = [(bb5[0] + bb5[2]) / 2, (bb5[1] + bb5[3]) / 2]
cd = [(bbd[0] + bbd[2]) / 2, (bbd[1] + bbd[3]) / 2]
# the drawing of image 5 is wider than tall; fit it to the frame's square cross on each axis
sx = (bbd[2] - bbd[0]) / (bb5[2] - bb5[0])
sy = (bbd[3] - bbd[1]) / (bb5[3] - bb5[1])
scale = (sx + sy) / 2
print('image 5 cross', bb5, 'sx %.3f sy %.3f' % (sx, sy))
sw, sh = int(round(img5.shape[1] * sx)), int(round(img5.shape[0] * sy))
d5s = cv2.resize(d5, (sw, sh), interpolation=cv2.INTER_AREA)
pivot = [c5[0] * sx, c5[1] * sy]
save_rgba('dpad_up.webp', d5s)
layout['frame']['dpad'] = {'center': cd, 'hitRadius': max(bbd[2] - bbd[0], bbd[3] - bbd[1]) * 0.62,
                           'sprite': 'dpad_up.webp', 'pivot': pivot,
                           'bindings': ['GAMEPAD_DPAD_UP', 'GAMEPAD_DPAD_RIGHT', 'GAMEPAD_DPAD_DOWN', 'GAMEPAD_DPAD_LEFT']}
print('dpad up-frame bbox', bbd, 'center', cd, 'sprite scale %.3f size %dx%d' % (scale, sw, sh))

# ---------------------------------------------------------------- stick cap from image 3
bbs, cs = yellow_blob(img3, (212, 720))
r_cap = max(bbs[2] - bbs[0], bbs[3] - bbs[1]) / 2 + 7
size = int(2 * r_cap + 4)
x0 = int(round(cs[0] - size / 2)); y0 = int(round(cs[1] - size / 2))
cap = cv2.cvtColor(safe_crop(img3, x0, y0, size, size), cv2.COLOR_BGR2BGRA)
yy, xx = np.mgrid[0:size, 0:size].astype(np.float32)
dist = np.sqrt((xx + 0.5 - size / 2) ** 2 + (yy + 0.5 - size / 2) ** 2)
cap[..., 3] = (np.clip(r_cap - dist + 0.5, 0, 1) * 255).astype(np.uint8)
save_rgba('stick.webp', cap)
for cx, cy, bx, by in [(214, 721, 'GAMEPAD_LEFT_THUMB_RIGHT', 'GAMEPAD_LEFT_THUMB_DOWN'),
                       (1321, 724, 'GAMEPAD_RIGHT_THUMB_RIGHT', 'GAMEPAD_RIGHT_THUMB_DOWN')]:
    layout['frame']['sticks'].append({'center': [cx, cy], 'sprite': 'stick.webp', 'radius': r_cap,
                                      'travel': 42, 'touchRadius': 175, 'fullTilt': 95,
                                      'bindingX': bx, 'bindingY': by})
print('stick cap radius %.1f from %s' % (r_cap, bbs))

# ---------------------------------------------------------------- Standard HUD sprites (1)
bg = np.median(img1[5:40, 600:900].reshape(-1, 3), axis=0)
diff = np.linalg.norm(img1.astype(np.float32) - bg.astype(np.float32), axis=2)
fg = (diff > 34).astype(np.uint8)
fg = cv2.morphologyEx(fg, cv2.MORPH_CLOSE, np.ones((5, 5), np.uint8))
n, lab, st, ce = cv2.connectedComponentsWithStats(fg, 8)
std = []
for i in range(1, n):
    x, y, w, h, area = st[i]
    if area < 3000:
        continue
    comp = (lab == i).astype(np.uint8)
    cnts, _ = cv2.findContours(comp, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_NONE)
    filled = np.zeros_like(comp)
    cv2.drawContours(filled, cnts, -1, 1, thickness=cv2.FILLED)
    pad = 4
    x0, y0, x1, y1 = max(0, x - pad), max(0, y - pad), min(W, x + w + pad), min(H, y + h + pad)
    a = cv2.GaussianBlur(filled.astype(np.float32), (3, 3), 0.8)[y0:y1, x0:x1]
    spr = cv2.cvtColor(img1[y0:y1, x0:x1], cv2.COLOR_BGR2BGRA)
    spr[..., 3] = (a * 255).astype(np.uint8)
    std.append(([int(x0), int(y0), int(x1), int(y1)], spr))
std.sort(key=lambda s: (s[0][1] // 150, s[0][0]))
print('standard sprites', [s[0] for s in std])
names = {}
for bb, spr in std:
    cx, cy = (bb[0] + bb[2]) / 2, (bb[1] + bb[3]) / 2
    if cy < 230 and cx < 350: key = 'lb_lt'
    elif cy < 230 and cx < 768: key = 'view'
    elif cy < 230 and cx < 1150: key = 'menu'
    elif cy < 230: key = 'rb_rt'
    elif cy < 680 and cx < 768: key = 'dpad'
    elif cy < 680: key = 'abxy'
    elif cx < 768: key = 'lstick'
    else: key = 'rstick'
    names[key] = (bb, spr)
    save_rgba('std_%s.webp' % key, spr)

# button discs inside the standard sprites (pressed = drawn sunk and darker in the app)
def disc(img, seed):
    bb, c = yellow_blob(img, seed)
    return bb, c

std_buttons = []
for name, binding, seed in [('lb', 'GAMEPAD_BUTTON_L1', (174, 141)), ('lt', 'GAMEPAD_BUTTON_L2', (178, 262)),
                            ('view', 'GAMEPAD_BUTTON_SELECT', (520, 130)), ('menu', 'GAMEPAD_BUTTON_START', (1021, 120)),
                            ('rb', 'GAMEPAD_BUTTON_R1', (1358, 143)), ('rt', 'GAMEPAD_BUTTON_R2', (1290, 262)),
                            ('y', 'GAMEPAD_BUTTON_Y', (1333, 418)), ('x', 'GAMEPAD_BUTTON_X', (1247, 500)),
                            ('b', 'GAMEPAD_BUTTON_B', (1417, 500)), ('a', 'GAMEPAD_BUTTON_A', (1304, 588))]:
    if name in ('lt', 'rt'):
        bb, c = blob(img1, seed, 16)
    else:
        bb, c = disc(img1, seed)
    w, h = bb[2] - bb[0], bb[3] - bb[1]
    # pressed look: the button sinks into a dark socket (90% size, darker), like the pressed frame art
    m = 8
    x0, y0, x1, y1 = bb[0] - m, bb[1] - m, bb[2] + m, bb[3] + m
    region = img1[y0:y1, x0:x1].astype(np.float32)
    rh, rw = region.shape[:2]
    if name in ('lt', 'rt'):
        bm = np.zeros((rh, rw), np.uint8)
        cv2.ellipse(bm, (rw // 2, rh // 2), (w // 2, h // 2), 0, 0, 360, 1, -1)
    else:
        b_, g_, r_ = [img1[y0:y1, x0:x1, i].astype(int) for i in range(3)]
        bm = ((r_ > 150) & (g_ > 100) & (b_ < 110) & (r_ - b_ > 100)).astype(np.uint8)
        bm = cv2.morphologyEx(bm, cv2.MORPH_CLOSE, np.ones((9, 9), np.uint8))
        cnts, _ = cv2.findContours(bm, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_NONE)
        bm = np.zeros_like(bm)
        cv2.drawContours(bm, [max(cnts, key=cv2.contourArea)], -1, 1, thickness=cv2.FILLED)
    outline = cv2.dilate(bm, cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (11, 11)))
    socket_a = cv2.GaussianBlur(outline.astype(np.float32), (7, 7), 2)
    out = np.zeros((rh, rw, 4), np.float32)
    out[..., :3] = np.array([18, 4, 22], np.float32)       # dark socket (BGR)
    out[..., 3] = socket_a
    M = cv2.getRotationMatrix2D((rw / 2, rh / 2), 0, 0.9)
    btn = cv2.warpAffine(region * 0.8, M, (rw, rh), flags=cv2.INTER_LINEAR)
    btn_a = cv2.warpAffine(cv2.GaussianBlur(outline.astype(np.float32), (3, 3), 0.8), M, (rw, rh))
    out[..., :3] = out[..., :3] * (1 - btn_a[..., None]) + btn * btn_a[..., None]
    out[..., 3] = np.maximum(out[..., 3], btn_a)
    o8 = np.clip(out, 0, 255).astype(np.uint8)
    o8[..., 3] = np.clip(out[..., 3] * 255, 0, 255).astype(np.uint8)
    save_rgba('std_pressed_%s.webp' % name, o8)
    std_buttons.append({'id': name, 'binding': binding, 'rect': bb,
                        'hit': [bb[0] - 14, bb[1] - 14, bb[2] + 14, bb[3] + 14],
                        'pressed': 'std_pressed_%s.webp' % name, 'pressedAt': [x0, y0, x1, y1]})
    print('std %-5s %s' % (name, bb))
sticks_std = []
for key, bx, by in [('lstick', 'GAMEPAD_LEFT_THUMB_RIGHT', 'GAMEPAD_LEFT_THUMB_DOWN'),
                    ('rstick', 'GAMEPAD_RIGHT_THUMB_RIGHT', 'GAMEPAD_RIGHT_THUMB_DOWN')]:
    bb, _ = names[key]
    seed = (int((bb[0] + bb[2]) / 2), int((bb[1] + bb[3]) / 2))
    cbb, cc = yellow_blob(img1, seed)
    rc = max(cbb[2] - cbb[0], cbb[3] - cbb[1]) / 2 + 6
    size = int(2 * rc + 4)
    x0 = int(round(cc[0] - size / 2)); y0 = int(round(cc[1] - size / 2))
    capi = cv2.cvtColor(safe_crop(img1, x0, y0, size, size), cv2.COLOR_BGR2BGRA)
    yy, xx = np.mgrid[0:size, 0:size].astype(np.float32)
    dd = np.sqrt((xx + 0.5 - size / 2) ** 2 + (yy + 0.5 - size / 2) ** 2)
    capi[..., 3] = (np.clip(rc - dd + 0.5, 0, 1) * 255).astype(np.uint8)
    save_rgba('std_%s_cap.webp' % key, capi)
    # ring with a dark hollow where the cap was, so a moved cap shows depth behind it
    ring = cv2.imread(os.path.join(OUT, 'std_%s.webp' % key), cv2.IMREAD_UNCHANGED)
    lx, ly = cc[0] - bb[0], cc[1] - bb[1]
    hollow = np.zeros(ring.shape[:2], np.uint8)
    cv2.circle(hollow, (int(round(lx)), int(round(ly))), int(rc - 2), 255, -1, cv2.LINE_AA)
    shade = np.dstack([np.full(ring.shape[:2], v, np.uint8) for v in (12, 4, 30)])
    hm = (hollow.astype(np.float32) / 255)[..., None]
    ring[..., :3] = (ring[..., :3] * (1 - hm) + shade * hm).astype(np.uint8)
    save_rgba('std_%s.webp' % key, ring)
    sticks_std.append({'base': 'std_%s.webp' % key, 'baseRect': bb, 'cap': 'std_%s_cap.webp' % key,
                       'center': cc, 'radius': rc, 'travel': 40, 'touchRadius': 185, 'fullTilt': 95,
                       'bindingX': bx, 'bindingY': by})
dbb, dc = yellow_blob(img1, (186, 500))
layout['standard'] = {
    'sprites': [{'file': 'std_%s.webp' % k, 'rect': names[k][0]} for k in ('lb_lt', 'view', 'menu', 'rb_rt', 'dpad', 'abxy')],
    'buttons': std_buttons, 'sticks': sticks_std,
    'dpad': {'center': [(dbb[0] + dbb[2]) / 2, (dbb[1] + dbb[3]) / 2],
             'hitRadius': max(dbb[2] - dbb[0], dbb[3] - dbb[1]) * 0.62, 'rect': dbb,
             'sprite': 'dpad_up.webp',
             'spriteScale': [(dbb[2] - dbb[0]) / (bbd[2] - bbd[0]), (dbb[3] - dbb[1]) / (bbd[3] - bbd[1])],
             'pivot': pivot,
             'bindings': ['GAMEPAD_DPAD_UP', 'GAMEPAD_DPAD_RIGHT', 'GAMEPAD_DPAD_DOWN', 'GAMEPAD_DPAD_LEFT']}}

json.dump(layout, open(os.path.join(OUT, 'skin.json'), 'w'), indent=1)

# ---------------------------------------------------------------- previews
def over(dst, src, x, y):
    h, w = src.shape[:2]
    x0, y0 = max(0, x), max(0, y)
    x1, y1 = min(dst.shape[1], x + w), min(dst.shape[0], y + h)
    s = src[y0 - y:y1 - y, x0 - x:x1 - x]
    a = s[..., 3:4].astype(np.float32) / 255
    dst[y0:y1, x0:x1, :3] = (dst[y0:y1, x0:x1, :3] * (1 - a) + s[..., :3] * a).astype(np.uint8)


def scene():
    bgimg = np.zeros((H, W, 4), np.uint8)
    bgimg[..., 0] = np.linspace(200, 120, W)[None, :]
    bgimg[..., 1] = np.linspace(140, 90, H)[:, None]
    bgimg[..., 2] = 60
    bgimg[..., 3] = 255
    return bgimg

for state in ('idle', 'pressed'):
    c = scene()
    over(c, frame, 0, 0)
    for b in layout['frame']['buttons']:
        if state == 'pressed':
            over(c, cv2.imread(os.path.join(OUT, b['pressed']), cv2.IMREAD_UNCHANGED), b['pressedAt'][0], b['pressedAt'][1])
    if state == 'pressed':
        d = layout['frame']['dpad']
        spr = cv2.imread(os.path.join(OUT, 'dpad_up.webp'), cv2.IMREAD_UNCHANGED)
        over(c, spr, int(round(d['center'][0] - d['pivot'][0])), int(round(d['center'][1] - d['pivot'][1])))
    capi = cv2.imread(os.path.join(OUT, 'stick.webp'), cv2.IMREAD_UNCHANGED)
    for i, s in enumerate(layout['frame']['sticks']):
        ox = (0 if state == 'idle' else (42 if i == 0 else -30))
        oy = (0 if state == 'idle' else (-20 if i == 0 else 30))
        over(c, capi, int(round(s['center'][0] + ox - capi.shape[1] / 2)), int(round(s['center'][1] + oy - capi.shape[0] / 2)))
    cv2.imwrite('preview/frame_%s.png' % state, c[..., :3])

c = scene()
for spr in layout['standard']['sprites']:
    over(c, cv2.imread(os.path.join(OUT, spr['file']), cv2.IMREAD_UNCHANGED), spr['rect'][0], spr['rect'][1])
for s in layout['standard']['sticks']:
    base = cv2.imread(os.path.join(OUT, s['base']), cv2.IMREAD_UNCHANGED)
    cap = cv2.imread(os.path.join(OUT, s['cap']), cv2.IMREAD_UNCHANGED)
    bb = names['lstick' if 'LEFT' in s['bindingX'] else 'rstick'][0]
    over(c, base, bb[0], bb[1])
    over(c, cap, int(round(s['center'][0] + 30 - cap.shape[1] / 2)), int(round(s['center'][1] - 20 - cap.shape[0] / 2)))
for b in layout['standard']['buttons']:
    if b['id'] in ('lb', 'rt', 'a', 'view'):
        over(c, cv2.imread(os.path.join(OUT, b['pressed']), cv2.IMREAD_UNCHANGED), b['pressedAt'][0], b['pressedAt'][1])
cv2.imwrite('preview/standard.png', c[..., :3])
print('assets:', sorted(os.listdir(OUT)))

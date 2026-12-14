import cv2, numpy as np, os, sys
SRC, RES = sys.argv[1], sys.argv[2]   # source image, output res folder
im = cv2.imread(SRC, cv2.IMREAD_UNCHANGED)
a = im[..., 3].astype(np.float32)
a[a < 24] = 0                                   # drop the faint specks around the cut-out
im[..., 3] = a.astype(np.uint8)
ys, xs = np.where(im[..., 3] > 0)
x0, y0, x1, y1 = xs.min(), ys.min(), xs.max() + 1, ys.max() + 1
art = im[y0:y1, x0:x1]
cx, cy = (x1 - x0) / 2, (y1 - y0) / 2
yy, xx = np.where(art[..., 3] > 40)
reach = np.sqrt(((xx + .5 - cx) ** 2 + (yy + .5 - cy) ** 2)).max()   # furthest visible pixel from the middle

def place(size, radius_frac, bg=None, shape=None):
    """Character centred on a size x size canvas, its furthest pixel at radius_frac * size from the middle."""
    s = radius_frac * size / reach
    w, h = max(1, round(art.shape[1] * s)), max(1, round(art.shape[0] * s))
    interp = cv2.INTER_AREA if s < 1 else cv2.INTER_LANCZOS4
    a8 = cv2.resize(art, (w, h), interpolation=interp).astype(np.float32)
    a8 = np.clip(a8, 0, 255)
    canvas = np.zeros((size, size, 4), np.float32)
    if bg is not None:
        m = np.zeros((size, size), np.uint8)
        if shape == 'circle':
            cv2.circle(m, (size * 4 // 2, size * 4 // 2), size * 4 // 2 - 2, 255, -1, cv2.LINE_AA, 2)
        else:
            r = int(size * 0.18)
            m4 = np.zeros((size * 4, size * 4), np.uint8)
            cv2.rectangle(m4, (r * 4, 0), (size * 4 - r * 4, size * 4), 255, -1)
            cv2.rectangle(m4, (0, r * 4), (size * 4, size * 4 - r * 4), 255, -1)
            for px, py in ((r, r), (size - r, r), (r, size - r), (size - r, size - r)):
                cv2.circle(m4, (px * 4, py * 4), r * 4, 255, -1, cv2.LINE_AA)
            m = cv2.resize(m4, (size, size), interpolation=cv2.INTER_AREA)
        canvas[..., :3] = bg
        canvas[..., 3] = m
    ox, oy = round(size / 2 - w / 2), round(size / 2 - h / 2)
    fa = a8[..., 3:4] / 255.0
    region = canvas[oy:oy + h, ox:ox + w]
    ba = region[..., 3:4] / 255.0
    out_a = fa + ba * (1 - fa)
    region[..., :3] = np.where(out_a > 0, (a8[..., :3] * fa + region[..., :3] * ba * (1 - fa)) / np.maximum(out_a, 1e-6), 0)
    region[..., 3:4] = out_a * 255
    return np.clip(canvas, 0, 255).astype(np.uint8)

WHITE = (255, 255, 255)
os.makedirs(os.path.join(RES, 'drawable-nodpi'), exist_ok=True)
cv2.imwrite(os.path.join(RES, 'drawable-nodpi', 'tugboat_icon_fg.png'), place(432, 35 / 108))
for d, px in (('mdpi', 48), ('hdpi', 72), ('xhdpi', 96), ('xxhdpi', 144), ('xxxhdpi', 192)):
    os.makedirs(os.path.join(RES, 'mipmap-' + d), exist_ok=True)
    cv2.imwrite(os.path.join(RES, 'mipmap-' + d, 'ic_launcher.png'), place(px, 0.42, WHITE, 'square'))
    cv2.imwrite(os.path.join(RES, 'mipmap-' + d, 'ic_launcher_round.png'), place(px, 0.42, WHITE, 'circle'))
print('reach', reach, 'art', art.shape)

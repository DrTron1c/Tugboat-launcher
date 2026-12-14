"""Pressed-arm images for the D-pad: the pressed side of the main D-pad sinks and darkens (tip most,
like the cross tilting on its pivot). Writes dpad_<style>_<dir>.webp and adds them to skin.json."""
import cv2, numpy as np, json, os, sys
SKIN = sys.argv[1]
j = json.load(open(os.path.join(SKIN, 'skin.json')))

def cross_mask(img):
    b, g, r = [img[..., i].astype(int) for i in range(3)]
    yellow = ((r > 150) & (g > 100) & (b < 110) & (r - b > 100)).astype(np.uint8)
    cnts, _ = cv2.findContours(yellow, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_NONE)
    m = np.zeros_like(yellow)
    cv2.drawContours(m, [max(cnts, key=cv2.contourArea)], -1, 1, thickness=cv2.FILLED)   # arrows filled in
    m = cv2.morphologyEx(m, cv2.MORPH_CLOSE, np.ones((9, 9), np.uint8))
    return m

def make(img_bgra, offset, style):
    img = img_bgra[..., :3].astype(np.float32)
    cross = cross_mask(img_bgra)
    ys, xs = np.nonzero(cross)
    cx, cy = xs.mean(), ys.mean()
    # the cross plus its dark outline
    with_rim = cv2.dilate(cross, cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (13, 13)))
    H, W = cross.shape
    yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)
    out = []
    for d, (ux, uy) in enumerate(((0, -1), (1, 0), (0, 1), (-1, 0))):     # up, right, down, left
        along = (xx - cx) * ux + (yy - cy) * uy          # distance towards this side
        across = np.abs((xx - cx) * uy - (yy - cy) * ux)
        wedge = np.clip((along - across) / 10.0 + 0.5, 0, 1)  # soft-edged 90 degree wedge
        region = with_rim.astype(np.float32) * wedge
        reach = along[cross > 0].max()
        t = np.clip(along / reach, 0, 1)
        e = np.clip((t - 0.2) / 0.8, 0, 1)
        shade = 1.0 - 0.36 * e * e * (3 - 2 * e)          # untouched at the pivot, tip darkest
        # sink: content pulled 4 px towards the middle
        M = np.float32([[1, 0, -4 * ux], [0, 1, -4 * uy]])
        moved = cv2.warpAffine(img, M, (W, H), borderMode=cv2.BORDER_REPLICATE)
        moved_cross = cv2.warpAffine(with_rim.astype(np.float32), M, (W, H))
        pressed = moved * shade[..., None]
        socket = np.array([22, 8, 26], np.float32)          # dark gap left at the tip
        col = pressed * moved_cross[..., None] + socket * (1 - moved_cross[..., None])
        a = np.clip(region, 0, 1)
        ys2, xs2 = np.nonzero(a > 0.01)
        x0, y0, x1, y1 = xs2.min(), ys2.min(), xs2.max() + 1, ys2.max() + 1
        rgba = np.zeros((y1 - y0, x1 - x0, 4), np.uint8)
        rgba[..., :3] = np.clip(col[y0:y1, x0:x1], 0, 255)
        rgba[..., 3] = np.clip(a[y0:y1, x0:x1] * 255, 0, 255)
        name = 'dpad_%s_%s.webp' % (style, ('up', 'right', 'down', 'left')[d])
        cv2.imwrite(os.path.join(SKIN, name), rgba, [cv2.IMWRITE_WEBP_QUALITY, 101])
        out.append({'file': name, 'rect': [int(x0 + offset[0]), int(y0 + offset[1]), int(x1 + offset[0]), int(y1 + offset[1])]})
    return out

frame = cv2.imread(os.path.join(SKIN, 'frame.webp'), cv2.IMREAD_UNCHANGED)
fx0, fy0, fx1, fy1 = 60, 290, 370, 600                      # around the frame's D-pad
j['frame']['dpad']['pressedArms'] = make(frame[fy0:fy1, fx0:fx1], (fx0, fy0), 'frame')
sprite = [s for s in j['standard']['sprites'] if s['file'] == 'std_dpad.webp'][0]
std = cv2.imread(os.path.join(SKIN, 'std_dpad.webp'), cv2.IMREAD_UNCHANGED)
assert std.shape[1] == sprite['rect'][2] - sprite['rect'][0] and std.shape[0] == sprite['rect'][3] - sprite['rect'][1]
j['standard']['dpad']['pressedArms'] = make(std, (sprite['rect'][0], sprite['rect'][1]), 'std')
for k in ('frame', 'standard'):
    for key in ('sprite', 'pivot', 'spriteScale'):
        j[k]['dpad'].pop(key, None)
json.dump(j, open(os.path.join(SKIN, 'skin.json'), 'w'), indent=1)
print(json.dumps({k: j[k]['dpad']['pressedArms'] for k in ('frame', 'standard')}))

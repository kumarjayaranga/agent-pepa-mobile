"""Recolour Agent Pepa logo art to the Factory teal palette: purple -> teal/cyan, orange -> interface gold, chrome -> faint teal."""
import sys, numpy as np
from PIL import Image
def hsv(rgb):
    r, g, b = rgb[..., 0], rgb[..., 1], rgb[..., 2]
    mx = rgb.max(-1); mn = rgb.min(-1); d = mx - mn
    h = np.zeros_like(mx)
    m = d > 1e-6
    rm = m & (mx == r); gm = m & (mx == g) & ~rm; bm = m & ~rm & ~gm
    h[rm] = ((g - b)[rm] / d[rm]) % 6; h[gm] = (b - r)[gm] / d[gm] + 2; h[bm] = (r - g)[bm] / d[bm] + 4
    h = h * 60; s = np.where(mx > 1e-6, d / np.maximum(mx, 1e-6), 0)
    return h, s, mx
def rgb_(h, s, v):
    c = v * s; hp = (h % 360) / 60; x = c * (1 - np.abs(hp % 2 - 1)); z = np.zeros_like(h)
    i = np.floor(hp).astype(int) % 6
    sel = [(c, x, z), (x, c, z), (z, c, x), (z, x, c), (x, z, c), (c, z, x)]
    out = np.zeros(h.shape + (3,))
    for k, (a, b2, c2) in enumerate(sel):
        mk = i == k; out[mk, 0] = a[mk]; out[mk, 1] = b2[mk]; out[mk, 2] = c2[mk]
    return out + (v - c)[..., None]
def recolor(im):
    im = im.convert('RGBA'); a = np.asarray(im).astype(float) / 255
    rgb = a[..., :3]; h, s, v = hsv(rgb)
    purple = (s > .18) & (h >= 225) & (h <= 335)
    orange = (s > .18) & ((h < 62) | (h > 340))
    chrome = s <= .18
    h2, s2, v2 = h.copy(), s.copy(), v.copy()
    # purple -> Factory teal/cyan (darker purples become deep teal, light ones cyan)
    h2[purple] = 188 + (h[purple] - 275) * .12
    s2[purple] = np.clip(s[purple] * .92, 0, 1)
    v2[purple] = np.clip(v[purple] * 1.08, 0, 1)
    # orange/red/yellow -> interface gold (#ffb21e ~ 39 deg), keep the light-to-dark ramp
    hh = np.where(h[orange] > 300, h[orange] - 360, h[orange])
    h2[orange] = 39 + (hh - 32) * .45
    # chrome / white: a faint teal tint like the window frames
    h2[chrome] = 190
    s2[chrome] = np.clip(s[chrome] + .10 * v[chrome], 0, .3)
    out = rgb_(h2, s2, v2)
    res = np.concatenate([out, a[..., 3:]], -1)
    return Image.fromarray((np.clip(res, 0, 1) * 255).round().astype(np.uint8), 'RGBA')
if __name__ == '__main__':
    for src, dst in zip(sys.argv[1::2], sys.argv[2::2]):
        recolor(Image.open(src)).save(dst); print(dst)

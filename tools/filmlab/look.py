"""Model izgleda filma -> 3D LUT (.cube).

Sekcija "look" u profile.json opisuje boje i tonove filma. Ovaj modul je pretvara u
3D LUT koji aplikacija primjenjuje (ulaz/izlaz: sRGB 0..1).

Polja sekcije "look" (sva su opcionalna):
  bw              true za crno-bijeli film
  bw_mix          [r, g, b] spektralna osjetljivost C/B filma (linearni RGB, normalizira se)
  exposure        pomak ekspozicije u stopama
  tone_curve      [[ulaz, izlaz], ...] na perceptualnoj svjetlini (OKLab L, 0..1)
  saturation      globalna zasićenost (1 = bez promjene)
  sat_shadows     dodatna zasićenost u sjenama
  sat_highlights  dodatna zasićenost u svjetlima
  hue_shifts      [{"hue": stupnjevi, "width": stupnjevi, "shift": stupnjevi, "sat": faktor}, ...]
  shadow_tint     [a, b] OKLab pomak boje u sjenama
  midtone_tint    [a, b] u srednjim tonovima
  highlight_tint  [a, b] u svjetlima
  toning          [a, b] obojenje C/B slike (npr. topli ton papira), primjenjuje se kao midtone_tint
"""
from __future__ import annotations

import numpy as np

# ---------------------------------------------------------------- boje

def srgb_to_linear(c):
    c = np.asarray(c, dtype=np.float64)
    return np.where(c <= 0.04045, c / 12.92, ((c + 0.055) / 1.055) ** 2.4)


def linear_to_srgb(c):
    c = np.clip(np.asarray(c, dtype=np.float64), 0.0, 1.0)
    return np.where(c <= 0.0031308, c * 12.92, 1.055 * np.power(c, 1 / 2.4) - 0.055)


_M1 = np.array([[0.4122214708, 0.5363325363, 0.0514459929],
                [0.2119034982, 0.6806995451, 0.1073969566],
                [0.0883024619, 0.2817188376, 0.6299787005]])
_M2 = np.array([[0.2104542553, 0.7936177850, -0.0040720468],
                [1.9779984951, -2.4285922050, 0.4505937099],
                [0.0259040371, 0.7827717662, -0.8086757660]])
_M1i = np.linalg.inv(_M1)
_M2i = np.linalg.inv(_M2)


def linear_to_oklab(rgb):
    lms = rgb @ _M1.T
    return np.cbrt(lms) @ _M2.T


def oklab_to_linear(lab):
    lms_ = lab @ _M2i.T
    return (lms_ ** 3) @ _M1i.T


def srgb_to_oklab(c):
    return linear_to_oklab(srgb_to_linear(c))


# ---------------------------------------------------------------- krivulje

def monotone_curve(points):
    """Monotona kubna interpolacija (Fritsch–Carlson) kroz kontrolne točke."""
    pts = np.array(sorted(points), dtype=np.float64)
    x, y = pts[:, 0], pts[:, 1]
    n = len(x)
    if n == 1:
        return lambda v: np.full_like(np.asarray(v, dtype=np.float64), y[0])
    h = np.diff(x)
    d = np.diff(y) / h
    m = np.zeros(n)
    m[0], m[-1] = d[0], d[-1]
    for i in range(1, n - 1):
        if d[i - 1] * d[i] <= 0:
            m[i] = 0.0
        else:
            w1 = 2 * h[i] + h[i - 1]
            w2 = h[i] + 2 * h[i - 1]
            m[i] = (w1 + w2) / (w1 / d[i - 1] + w2 / d[i])

    def f(v):
        v = np.asarray(v, dtype=np.float64)
        vc = np.clip(v, x[0], x[-1])
        k = np.clip(np.searchsorted(x, vc) - 1, 0, n - 2)
        t = (vc - x[k]) / h[k]
        t2, t3 = t * t, t * t * t
        h00 = 2 * t3 - 3 * t2 + 1
        h10 = t3 - 2 * t2 + t
        h01 = -2 * t3 + 3 * t2
        h11 = t3 - t2
        out = h00 * y[k] + h10 * h[k] * m[k] + h01 * y[k + 1] + h11 * h[k] * m[k + 1]
        # linearni nastavak izvan raspona
        out = np.where(v < x[0], y[0] + (v - x[0]) * m[0], out)
        out = np.where(v > x[-1], y[-1] + (v - x[-1]) * m[-1], out)
        return out

    return f


def zone_weights(L):
    """Težine sjena / srednjih tonova / svjetala na OKLab L (zbroj = 1)."""
    sh = np.clip(1.0 - L / 0.55, 0.0, 1.0) ** 2
    hi = np.clip((L - 0.55) / 0.45, 0.0, 1.0) ** 2
    mid = 1.0 - sh - hi
    return sh, mid, hi


def _ang_diff(a, b):
    return (a - b + 180.0) % 360.0 - 180.0


# ---------------------------------------------------------------- primjena izgleda

def apply_look(rgb, look: dict):
    """rgb: (..., 3) sRGB 0..1  ->  (..., 3) sRGB 0..1"""
    rgb = np.asarray(rgb, dtype=np.float64)
    lin = srgb_to_linear(rgb) * (2.0 ** look.get("exposure", 0.0))
    curve = monotone_curve(look.get("tone_curve", [[0, 0], [1, 1]]))

    if look.get("bw", False):
        mix = np.array(look.get("bw_mix", [0.2126, 0.7152, 0.0722]), dtype=np.float64)
        mix = mix / mix.sum()
        y = np.clip(lin @ mix, 0.0, None)
        L = np.cbrt(y)  # OKLab L neutralne sive
        L2 = np.clip(curve(L), 0.0, 1.0)
        a = np.zeros_like(L2)
        b = np.zeros_like(L2)
        ta, tb = look.get("toning", [0.0, 0.0])
        sh, mid, hi = zone_weights(L2)
        for key, w in (("shadow_tint", sh), ("midtone_tint", mid), ("highlight_tint", hi)):
            t = look.get(key, [0.0, 0.0])
            a = a + w * t[0]
            b = b + w * t[1]
        a = a + ta * (1 - np.abs(2 * L2 - 1))
        b = b + tb * (1 - np.abs(2 * L2 - 1))
        lab = np.stack([L2, a, b], axis=-1)
    else:
        lab = linear_to_oklab(lin)
        L, a, b = lab[..., 0], lab[..., 1], lab[..., 2]
        C = np.hypot(a, b)
        h = np.degrees(np.arctan2(b, a))

        sat_mul = np.ones_like(C)
        dh = np.zeros_like(h)
        for band in look.get("hue_shifts", []):
            w = np.exp(-0.5 * (_ang_diff(h, band["hue"]) / band.get("width", 30.0)) ** 2)
            dh += w * band.get("shift", 0.0)
            sat_mul *= 1.0 + w * (band.get("sat", 1.0) - 1.0)
        h = h + dh

        L2 = np.clip(curve(L), 0.0, 1.0)
        sh, mid, hi = zone_weights(L2)
        zone_sat = sh * look.get("sat_shadows", 1.0) + mid + hi * look.get("sat_highlights", 1.0)
        sat = sat_mul * zone_sat * look.get("saturation", 1.0)
        # Pojačanje zasićenosti djeluje slabije na već jake boje (kao film; izbjegava rezanje primara).
        knee = np.clip((C - 0.08) / 0.17, 0.0, 1.0)
        knee = knee * knee * (3 - 2 * knee)
        sat = np.where(sat > 1.0, 1.0 + (sat - 1.0) * (1.0 - knee), sat)
        C = C * sat
        # Izbjegni "neonske" boje u vrlo tamnim/svijetlim dijelovima
        C = C * np.clip(L2 / 0.12, 0.0, 1.0) * np.clip((1.0 - L2) / 0.06, 0.0, 1.0)

        a = C * np.cos(np.radians(h))
        b = C * np.sin(np.radians(h))
        for key, w in (("shadow_tint", sh), ("midtone_tint", mid), ("highlight_tint", hi)):
            t = look.get(key, [0.0, 0.0])
            a = a + w * t[0]
            b = b + w * t[1]
        lab = np.stack([L2, a, b], axis=-1)

    return linear_to_srgb(_gamut_map(lab))


def _gamut_map(lab):
    """Vrati boju u sRGB: miješanje prema sivoj iste luminancije (glatko, bez skokova kod primara)."""
    lin = oklab_to_linear(lab)
    Y = np.clip(lin @ np.array([0.2126, 0.7152, 0.0722]), 0.0, 1.0)[..., None]
    d = lin - Y
    with np.errstate(divide="ignore", invalid="ignore"):
        t_hi = np.where(d > 1e-9, (1.0 - Y) / d, np.inf)
        t_lo = np.where(d < -1e-9, -Y / d, np.inf)
    t = np.clip(np.min(np.minimum(t_hi, t_lo), axis=-1, keepdims=True), 0.0, 1.0)
    return np.clip(Y + d * t, 0.0, 1.0)


# ---------------------------------------------------------------- LUT

def build_lut(look: dict, size: int = 33):
    g = np.linspace(0.0, 1.0, size)
    b, gg, r = np.meshgrid(g, g, g, indexing="ij")  # R najbrže
    rgb = np.stack([r, gg, b], axis=-1).reshape(-1, 3)
    return np.clip(apply_look(rgb, look), 0.0, 1.0), size


def write_cube(path, data, size, title="RK Film"):
    with open(path, "w", encoding="utf-8") as f:
        f.write(f'TITLE "{title}"\n')
        f.write(f"LUT_3D_SIZE {size}\n")
        f.write("DOMAIN_MIN 0.0 0.0 0.0\nDOMAIN_MAX 1.0 1.0 1.0\n")
        for r, g, b in data:
            f.write(f"{r:.6f} {g:.6f} {b:.6f}\n")

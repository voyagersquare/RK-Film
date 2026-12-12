#!/usr/bin/env python3
"""Analiza uzoraka analognog filma -> početni profil (profile.json) + izvještaj.

    python3 tools/filmlab/analyze.py samples/potsdam_kino_100 --id potsdam_kino_100 \
        --name "Potsdam Kino 100" --iso 100 [--write]

Mjeri (bez referentnih digitalnih snimki, samo iz skenova filma):
  * je li film crno-bijeli
  * raspodjelu svjetline: crna/bijela točka, kontrast (IQR), nagib srednjih tonova
  * obojenje neutralnih tonova po zonama (sjene / srednji / svjetla) – za film u boji
  * zasićenost i pomak tonova "memorijskih" boja (koža, lišće, nebo) – za film u boji
  * zrno: jačinu po zonama svjetline, veličinu (autokorelacija) i udio obojenog zrna
  * vinjetu (rubovi naspram sredine)

Rezultat je POČETNA točka: sve brojke treba provjeriti renderom (filmcli) i doraditi.
JPEG kompresija i smanjivanje skenova uništavaju fino zrno – najbolje su originalni skenovi.
"""
from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

import numpy as np
from PIL import Image

sys.path.insert(0, str(Path(__file__).resolve().parent))
from look import srgb_to_oklab  # noqa: E402

FILMS = Path(__file__).resolve().parents[2] / "app" / "src" / "main" / "assets" / "films"

# Tipične vrijednosti za digitalnu (mobitel) fotografiju, OKLab L. Heuristika!
REF_IQR = 0.30
REF_CHROMA = 0.065
EXTS = {".jpg", ".jpeg", ".png", ".tif", ".tiff", ".webp"}


def load(path: Path, max_side=None):
    im = Image.open(path).convert("RGB")
    if max_side and max(im.size) > max_side:
        s = max_side / max(im.size)
        im = im.resize((round(im.width * s), round(im.height * s)), Image.LANCZOS)
    return np.asarray(im, dtype=np.float64) / 255.0


def box_blur(img, r):
    """Brzi box blur (2D) preko kumulativnih suma."""
    if r <= 0:
        return img
    pad = np.pad(img, ((r + 1, r), (r + 1, r)), mode="edge")
    c = pad.cumsum(0).cumsum(1)
    k = 2 * r + 1
    s = c[k:, k:] - c[:-k, k:] - c[k:, :-k] + c[:-k, :-k]
    return s / (k * k)


def gauss_blur(img, sigma):
    r = max(1, int(round(sigma * 0.9)))
    out = img
    for _ in range(3):
        out = box_blur(out, r)
    return out


def tone_stats(Ls):
    allL = np.concatenate([np.random.default_rng(0).choice(L.ravel(), min(L.size, 200_000), replace=False) for L in Ls])
    pct = {p: float(np.percentile(allL, p)) for p in (0.5, 2, 5, 10, 25, 50, 75, 90, 95, 98, 99.5)}
    return allL, pct


def grain_stats(gray_full, L_full):
    """Zrno iz homogenih područja: visokopropusni ostatak, po zonama svjetline."""
    lp = gauss_blur(gray_full, 3.0)
    resid = gray_full - lp
    # lokalna "tekstura" scene: gradijent niskopropusne slike
    gy, gx = np.gradient(gauss_blur(gray_full, 6.0))
    grad = np.hypot(gx, gy)
    B = 24
    h, w = gray_full.shape
    rows = []
    for y in range(0, h - B, B):
        for x in range(0, w - B, B):
            rows.append((float(grad[y:y + B, x:x + B].mean()), float(L_full[y:y + B, x:x + B].mean()),
                         float(resid[y:y + B, x:x + B].std()), y, x))
    rows = np.array(rows)
    if len(rows) == 0:
        return None
    flat = rows[rows[:, 0] <= np.percentile(rows[:, 0], 25)]
    zones = {}
    for name, lo, hi in (("shadows", 0.0, 0.35), ("midtones", 0.35, 0.75), ("highlights", 0.75, 0.97)):
        z = flat[(flat[:, 1] >= lo) & (flat[:, 1] < hi)]
        zones[name] = (float(np.median(z[:, 2])), len(z)) if len(z) >= 4 else (None, len(z))

    # veličina zrna: autokorelacija ostatka u najhomogenijim blokovima
    best = flat[np.argsort(flat[:, 0])[:60]]
    acs = []
    for _, _, _, y, x in best:
        blk = resid[int(y):int(y) + B, int(x):int(x) + B]
        blk = blk - blk.mean()
        v = (blk * blk).mean()
        if v <= 1e-10:
            continue
        ac1 = ((blk[:, 1:] * blk[:, :-1]).mean() + (blk[1:, :] * blk[:-1, :]).mean()) / (2 * v)
        ac2 = ((blk[:, 2:] * blk[:, :-2]).mean() + (blk[2:, :] * blk[:-2, :]).mean()) / (2 * v)
        acs.append((ac1, ac2))
    ac = np.median(np.array(acs), axis=0) if acs else np.array([0.0, 0.0])
    return zones, ac


def estimate_grain_size(ac1):
    """Iz autokorelacije na pomaku 1 px procijeni razmak mreže zrna (model: B-spline šum)."""
    # Empirijski izmjereno na sintetičkom zrnu iz FilmProcessor-a (vidi README).
    table = [(0.05, 0.6), (0.25, 1.0), (0.45, 1.4), (0.60, 1.8), (0.70, 2.2), (0.80, 3.0), (0.88, 4.0)]
    xs, ys = zip(*table)
    return float(np.interp(ac1, xs, ys))


def analyze(folder: Path):
    files = sorted(p for p in folder.iterdir() if p.suffix.lower() in EXTS)
    if not files:
        raise SystemExit(f"Nema slika u {folder}")
    Ls, chromas, labs, vign, grains, chroma_grain, heights = [], [], [], [], [], [], []
    for f in files:
        small = load(f, 1200)
        lab = srgb_to_oklab(small)
        Ls.append(lab[..., 0])
        chromas.append(np.hypot(lab[..., 1], lab[..., 2]))
        labs.append(lab)
        L = lab[..., 0]
        h, w = L.shape
        cy, cx = h // 2, w // 2
        center = L[cy - h // 6:cy + h // 6, cx - w // 6:cx + w // 6].mean()
        k = max(4, min(h, w) // 10)
        corners = np.mean([L[:k, :k].mean(), L[:k, -k:].mean(), L[-k:, :k].mean(), L[-k:, -k:].mean()])
        vign.append(float(corners / max(center, 1e-3)))

        full = load(f)
        heights.append(min(full.shape[:2]))
        gray = full @ np.array([0.2126, 0.7152, 0.0722])
        Lf = srgb_to_oklab(full)[..., 0]
        gs = grain_stats(gray, Lf)
        if gs:
            grains.append(gs)
        # obojeno zrno: ostatak u kromatskim kanalima naspram svjetline
        labf = srgb_to_oklab(full[: min(800, full.shape[0]), : min(800, full.shape[1])])
        res = [labf[..., i] - gauss_blur(labf[..., i], 3.0) for i in range(3)]
        chroma_grain.append(float((res[1].std() + res[2].std()) / 2 / max(res[0].std(), 1e-6)))

    allC = np.concatenate([c.ravel() for c in chromas])
    is_bw = float(np.median(allC)) < 0.012
    allL, pct = tone_stats(Ls)

    report = {"files": [f.name for f in files], "bw": is_bw, "median_chroma": float(np.median(allC)),
              "L_percentiles": pct}
    iqr = pct[75] - pct[25]
    report["iqr"] = iqr
    # nagib srednjih tonova: L(90)-L(10) naspram tipičnog
    report["contrast_ratio_vs_digital"] = iqr / REF_IQR

    # ---- tonska krivulja: crna/bijela točka + nagib oko srednje sive
    black = max(0.0, pct[0.5] - 0.01)
    white = min(1.0, pct[99.5] + 0.01)
    slope = float(np.clip(iqr / REF_IQR, 0.75, 1.6))
    mid_in, mid_out = 0.565, float(np.clip(0.565 + (pct[50] - 0.55) * 0.3, 0.45, 0.65))
    d = 0.22
    curve = [[0.0, round(black, 4)],
             [round(mid_in - d, 3), round(float(np.clip(mid_out - d * slope, black + 0.02, mid_out - 0.05)), 4)],
             [mid_in, round(mid_out, 4)],
             [round(mid_in + d, 3), round(float(np.clip(mid_out + d * slope, mid_out + 0.05, white - 0.02)), 4)],
             [1.0, round(white, 4)]]
    look = {"tone_curve": curve}

    if not is_bw:
        # obojenje neutralnih tonova po zonama
        tints = {}
        for name, lo, hi in (("shadow_tint", 0.0, 0.4), ("midtone_tint", 0.4, 0.75), ("highlight_tint", 0.75, 1.0)):
            sel = []
            for lab, C in zip(labs, chromas):
                m = (C < 0.04) & (lab[..., 0] >= lo) & (lab[..., 0] < hi)
                if m.sum() > 200:
                    sel.append(np.median(lab[m][:, 1:], axis=0))
            if sel:
                t = np.clip(np.median(sel, axis=0) * 0.8, -0.03, 0.03)
                tints[name] = [round(float(t[0]), 4), round(float(t[1]), 4)]
        look.update(tints)
        colored = allC[allC > 0.02]
        sat = float(np.clip(np.median(colored) / REF_CHROMA, 0.6, 1.5)) if colored.size else 1.0
        look["saturation"] = round(sat, 3)
        # memorijske boje
        anchors = {"koža": (224, 172, 145), "lišće": (90, 130, 50), "nebo": (110, 160, 220),
                   "crvena": (200, 40, 40), "žuta": (230, 200, 60)}
        shifts = []
        allLab = np.concatenate([l.reshape(-1, 3) for l in labs])
        H = np.degrees(np.arctan2(allLab[:, 2], allLab[:, 1]))
        Cc = np.hypot(allLab[:, 1], allLab[:, 2])
        for name, rgb in anchors.items():
            a = srgb_to_oklab(np.array(rgb) / 255.0)
            ah = float(np.degrees(np.arctan2(a[2], a[1])))
            dh = (H - ah + 180) % 360 - 180
            m = (np.abs(dh) < 25) & (Cc > 0.04)
            if m.sum() < 500:
                continue
            mean_dh = float(np.degrees(np.arctan2(np.sin(np.radians(dh[m])).mean(), np.cos(np.radians(dh[m])).mean())))
            band_sat = float(np.median(Cc[m]) / max(np.median(colored), 1e-3))
            shifts.append({"name": name, "hue": round(ah, 1), "width": 25.0,
                           "shift": round(float(np.clip(mean_dh, -12, 12)), 1),
                           "pixels": int(m.sum()), "relative_chroma": round(band_sat, 3)})
        report["memory_colors"] = shifts
        look["hue_shifts"] = [{k: s[k] for k in ("hue", "width", "shift")} for s in shifts if abs(s["shift"]) >= 2]

    # ---- zrno
    zone_std = {"shadows": [], "midtones": [], "highlights": []}
    ac1s = []
    for zones, ac in grains:
        for k, (v, _) in zones.items():
            if v is not None:
                zone_std[k].append(v)
        ac1s.append(ac[0])
    med = {k: (float(np.median(v)) if v else None) for k, v in zone_std.items()}
    report["grain_std_by_zone"] = med
    report["grain_autocorr_1px"] = float(np.median(ac1s)) if ac1s else None
    peak = max([v for v in med.values() if v is not None] or [0.0])
    # FilmProcessor: std ≈ amount * 0.12 * w(L), w ≈ 0.5 u srednjim tonovima za tipične težine
    amount = float(np.clip(peak / (0.12 * 0.55), 0.0, 1.2))
    weights = {k: (round(float(np.clip(v / peak, 0.1, 1.0)), 2) if (v and peak) else 0.5) for k, v in med.items()}
    size_px = estimate_grain_size(report["grain_autocorr_1px"] or 0.3)
    ref_size = size_px * 3000.0 / float(np.median(heights))
    report["grain_size_px_in_samples"] = size_px
    report["sample_short_side_px"] = float(np.median(heights))
    grain = {"amount": round(amount, 3), "size": round(float(np.clip(ref_size, 1.0, 6.0)), 2),
             "chroma": 0.0 if is_bw else round(float(np.clip((np.median(chroma_grain) - 0.15) * 1.5, 0, 1)), 2),
             **weights, "roughness": 0.3}

    vig_ratio = float(np.median(vign))
    report["corner_to_center"] = vig_ratio
    vignette = {"amount": round(float(np.clip((1 - vig_ratio) * 0.5, 0.0, 0.35)), 3), "softness": 0.65}

    return report, look, grain, vignette, is_bw


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("folder", type=Path)
    ap.add_argument("--id", required=True)
    ap.add_argument("--name", required=True)
    ap.add_argument("--iso", type=int, default=400)
    ap.add_argument("--write", action="store_true", help="zapiši profile.json u assets/films/<id>/")
    args = ap.parse_args()

    report, look, grain, vignette, is_bw = analyze(args.folder)
    profile = {
        "id": args.id, "name": args.name, "type": "bw" if is_bw else "color", "iso": args.iso,
        "description": "", "lut": "lut.cube", "grain": grain,
        "halation": {"amount": 0.0, "threshold": 0.8, "radius": 0.01, "color": [1.0, 0.3, 0.08]},
        "vignette": vignette, "softness": 0.5, "look": look,
    }
    print("=== IZVJEŠTAJ ===")
    print(json.dumps(report, indent=2, ensure_ascii=False))
    print("=== PRIJEDLOG PROFILA ===")
    print(json.dumps(profile, indent=2, ensure_ascii=False))
    if args.write:
        out = FILMS / args.id
        out.mkdir(parents=True, exist_ok=True)
        (out / "profile.json").write_text(json.dumps(profile, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
        (out / "analysis.json").write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
        print(f"Zapisano u {out}")


if __name__ == "__main__":
    main()

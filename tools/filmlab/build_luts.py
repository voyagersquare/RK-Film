#!/usr/bin/env python3
"""Generira lut.cube za svaki film iz sekcije "look" u njegovom profile.json.

    python3 tools/filmlab/build_luts.py            # svi filmovi
    python3 tools/filmlab/build_luts.py potsdam    # samo filmovi čiji id sadrži "potsdam"
"""
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from look import build_lut, write_cube  # noqa: E402

FILMS = Path(__file__).resolve().parents[2] / "app" / "src" / "main" / "assets" / "films"


def main():
    filt = sys.argv[1] if len(sys.argv) > 1 else ""
    for prof in sorted(FILMS.glob("*/profile.json")):
        p = json.loads(prof.read_text(encoding="utf-8"))
        if filt not in p["id"]:
            continue
        look = p.get("look", {})
        if p.get("type") == "bw":
            look = {**look, "bw": True}
        data, size = build_lut(look, look.get("lut_size", 33))
        out = prof.parent / p.get("lut", "lut.cube")
        write_cube(out, data, size, p["name"])
        print(f"{p['id']}: {out.relative_to(FILMS.parents[4])}")


if __name__ == "__main__":
    main()

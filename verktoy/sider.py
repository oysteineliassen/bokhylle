#!/usr/bin/env python3
"""Sideanalyse i en chat (uten API): pakk ut en .bokhylle-sider-fil, sjekk svarene og pakk dem tilbake.

  python3 sider.py pakk-ut  "Bok bokhylle-sider.zip"  mappe/
      Pakker ut sider/ og sider.json, og lister sidene (nøkkel, sidetall).
  python3 sider.py sjekk    mappe/
      Sjekker mappe/analyser/<nøkkel>.json mot skjemaet i sider.json og sier hvilke sider som mangler.
  python3 sider.py pakk     mappe/  "Bok bokhylle-analyser.zip"
      Lager analysefilen av mappe/analyser/<nøkkel>.json (sider uten svar hoppes over).

Skriptet ligger også i hver sidefil, sammen med oppskriften LES-MEG.md.
Filformatet er beskrevet i app/src/main/java/no/oystein/bokhylle/backup/PageExchange.kt.
"""
import json
import pathlib
import sys
import zipfile


def les_meta(mappe):
    meta = json.loads((pathlib.Path(mappe) / "sider.json").read_text())
    if meta.get("format") != "bokhylle-sider":
        raise SystemExit("ikke en Bokhylle-sidefil")
    return meta


def pakk_ut(src, dst):
    dst = pathlib.Path(dst)
    dst.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(src) as z:
        for name in z.namelist():
            if ".." in name or name.startswith("/"):
                raise SystemExit(f"ugyldig filnavn i arkivet: {name}")
        z.extractall(dst)
    meta = les_meta(dst)
    (dst / "analyser").mkdir(exist_ok=True)
    del_ = f" (del {meta['part']} av {meta['parts']})" if meta.get("parts", 1) > 1 else ""
    print(f"«{meta.get('title')}»{del_}: {len(meta['pages'])} sider")
    for p in meta["pages"]:
        print(f"  {p['key']}  side {p.get('pageNumber') or '?'}  {p['image']}")


def feil_i(svar, skjema):
    """Feil i ett svar mot skjemaet (bare det appen trenger: felter, typer og blokktyper)."""
    feil = []
    if not isinstance(svar, dict):
        return ["svaret er ikke et JSON-objekt"]
    for felt in skjema["required"]:
        if felt not in svar:
            feil.append(f"mangler «{felt}»")
    if not isinstance(svar.get("blocks"), list):
        return feil + ["«blocks» er ikke en liste"]
    blokk = skjema["properties"]["blocks"]["items"]
    typer = blokk["properties"]["type"]["enum"]
    kinds = next((a["enum"] for a in blokk["properties"].get("kind", {}).get("anyOf", []) if "enum" in a), None)
    for i, b in enumerate(svar["blocks"]):
        if not isinstance(b, dict):
            feil.append(f"blokk {i} er ikke et objekt")
            continue
        for felt in blokk["required"]:
            if felt not in b:
                feil.append(f"blokk {i} mangler «{felt}» (sett null hvis den ikke gjelder)")
        if b.get("type") not in typer:
            feil.append(f"blokk {i}: ukjent type {b.get('type')!r}")
        bbox = b.get("bbox")
        if not (isinstance(bbox, list) and len(bbox) == 4 and all(isinstance(v, (int, float)) and 0 <= v <= 1 for v in bbox)):
            feil.append(f"blokk {i}: «bbox» skal være [x0, y0, x1, y1] mellom 0 og 1")
        if kinds is not None and b.get("kind") is not None and b.get("kind") not in kinds:
            feil.append(f"blokk {i}: ukjent kind {b.get('kind')!r}")
    return feil


def sjekk(mappe, stille=False):
    mappe = pathlib.Path(mappe)
    meta = les_meta(mappe)
    gode, mangler, feil = [], [], {}
    for p in meta["pages"]:
        fil = mappe / "analyser" / f"{p['key']}.json"
        if not fil.exists():
            mangler.append(p["key"])
            continue
        try:
            svar = json.loads(fil.read_text())
        except ValueError as e:
            feil[p["key"]] = [f"ugyldig JSON: {e}"]
            continue
        f = feil_i(svar, meta["schema"])
        if f:
            feil[p["key"]] = f
        else:
            gode.append((p["key"], svar))
    if not stille:
        print(f"{len(gode)} av {len(meta['pages'])} sider er i orden")
        for k in mangler:
            print(f"  mangler svar: {k}")
        for k, f in feil.items():
            print(f"  {k}: " + "; ".join(f))
    return meta, gode, feil


def pakk(src, dst):
    meta, gode, feil = sjekk(src, stille=True)
    if feil:
        raise SystemExit("rett feilene først (python3 sider.py sjekk): " + ", ".join(feil))
    with zipfile.ZipFile(dst, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("analyser.json", json.dumps(
            {"format": "bokhylle-analyser", "version": 1, "book": meta["book"],
             "pages": [{"key": k, "result": svar} for k, svar in gode]}, ensure_ascii=False))
    print(f"{dst}: {len(gode)} av {len(meta['pages'])} sider analysert")


if __name__ == "__main__":
    kommando = sys.argv[1] if len(sys.argv) > 1 else ""
    if kommando == "pakk-ut" and len(sys.argv) == 4:
        pakk_ut(sys.argv[2], sys.argv[3])
    elif kommando == "sjekk" and len(sys.argv) == 3:
        sjekk(sys.argv[2])
    elif kommando == "pakk" and len(sys.argv) == 4:
        pakk(sys.argv[2], sys.argv[3])
    else:
        raise SystemExit(__doc__)

#!/usr/bin/env python3
"""Baja de OpenStreetMap los cines de Argentina y arma docs/cines.json para Mirá+.
Lo corre GitHub Actions una vez por semana (.github/workflows/cines.yml). Sin pasos manuales."""
import json, sys, time, urllib.request, urllib.parse, datetime

Q = """[out:json][timeout:180];
area["ISO3166-1"="AR"][admin_level=2]->.ar;
(nwr["amenity"="cinema"](area.ar););
out center tags;"""
SERVERS = ["https://overpass-api.de/api/interpreter", "https://overpass.private.coffee/api/interpreter", "https://maps.mail.ru/osm/tools/overpass/api/interpreter", "https://overpass.kumi.systems/api/interpreter"]

def cadena(t):
    s = " ".join(t.get(k, "") for k in ("brand", "operator", "name")).lower()
    for k, v in (("cinemark", "cinemark"), ("hoyts", "cinemark"), ("cinépolis", "cinepolis"), ("cinepolis", "cinepolis"),
                 ("village", "cinepolis"), ("showcase", "showcase"), ("atlas", "atlas"), ("multiplex", "multiplex"),
                 ("cinemacenter", "cinemacenter"), ("cinema center", "cinemacenter")):
        if k in s:
            return v
    return ""

def main():
    data = None
    for u in [x for _ in range(3) for x in SERVERS]:
        if data: break
        try:
            req = urllib.request.Request(u, data=urllib.parse.urlencode({"data": Q}).encode(), headers={"User-Agent": "MiraMas/1.0 (github.com/aleknot696/Seriefilos)"})
            data = json.load(urllib.request.urlopen(req, timeout=240))
            break
        except Exception as e:
            print("falló", u, e, file=sys.stderr)
            time.sleep(20)
    if not data:
        sys.exit("No pude consultar OpenStreetMap")
    L, vistos = [], set()
    for e in data.get("elements", []):
        t = e.get("tags", {})
        lat = e.get("lat") or (e.get("center") or {}).get("lat")
        lon = e.get("lon") or (e.get("center") or {}).get("lon")
        n = t.get("name") or t.get("brand")
        if not (lat and lon and n):
            continue
        if t.get("disused") or t.get("disused:amenity") or t.get("abandoned"):
            continue
        k = (n.lower(), round(lat, 3), round(lon, 3))
        if k in vistos:
            continue
        vistos.add(k)
        o = {"n": n, "lat": round(lat, 5), "lon": round(lon, 5)}
        c = cadena(t)
        if c: o["c"] = c
        w = t.get("website") or t.get("contact:website") or t.get("url")
        if w and w.startswith("http"): o["web"] = w
        city = t.get("addr:city") or t.get("addr:suburb")
        if city: o["loc"] = city
        L.append(o)
    if len(L) < 100:
        sys.exit(f"Muy pocos cines ({len(L)}): no reemplazo la lista")
    L.sort(key=lambda x: (x.get("loc", ""), x["n"]))
    out = {"actualizado": datetime.date.today().isoformat(), "fuente": "© OpenStreetMap (ODbL)", "cines": L}
    json.dump(out, open("docs/cines.json", "w"), ensure_ascii=False, separators=(",", ":"))
    print(len(L), "cines")

main()

#!/usr/bin/env python3
"""Anota la dirección del buzón del hogar en el catálogo (docs/ y www/), con el formato de siempre.

Lo usa el workflow buzon.yml después de publicar el buzón en Cloudflare.
Uso:  python3 scripts/buzon_catalogo.py https://miramas-buzon.<cuenta>.workers.dev
"""
import json
import re
import sys

url = sys.argv[1].strip().rstrip("/") if len(sys.argv) > 1 else ""
if not re.match(r"^https://[\w.-]+$", url):
    sys.exit("la dirección tiene que ser https://algo")
for f in ("docs/catalogo.json", "www/catalogo.json"):
    with open(f, encoding="utf-8") as h:
        c = json.load(h)
    if c.get("buzon") == url:
        continue
    c["buzon"] = url
    with open(f, "w", encoding="utf-8") as h:
        h.write(json.dumps(c, ensure_ascii=False, indent=1))
    print(f"{f}: buzon = {url}")

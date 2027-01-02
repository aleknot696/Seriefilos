#!/usr/bin/env python3
"""Revisa que el catálogo (docs/catalogo.json) tenga la forma que espera la app.

La app baja este archivo de GitHub cada vez que se abre. Si trae algo mal formado,
la app lo limpia o lo descarta (ver catLimpiar en www/index.html), pero conviene
enterarse apenas se sube: este script lista todo lo que está mal.

Uso:  python3 scripts/validar_catalogo.py [archivo.json ...]
      (sin argumentos revisa docs/catalogo.json)
Termina con error (código 1) si hay algún problema grave.
"""
import datetime as dt
import json
import re
import sys

ID = re.compile(r"^[\w-]{1,32}$")
PELIGROSO = re.compile(r'[<>\\"`]')
FECHA_AR = re.compile(r"^\d{1,2}/\d{1,2}/\d{4}$")
MES = re.compile(r"^\d{4}-\d{2}$")


def _fecha(x):
    try:
        return dt.datetime.fromisoformat(str(x).replace("Z", "+00:00"))
    except (ValueError, TypeError):
        return None


def _num(x):
    return isinstance(x, (int, float)) and not isinstance(x, bool)


def validar(c):
    """Devuelve (errores, avisos): listas de textos."""
    E, A = [], []

    def texto(x, ruta, clave=""):
        if isinstance(x, str):
            if PELIGROSO.search(x):
                E.append(f"{ruta}: el texto tiene < > \\ \" o `")
            if clave == "n" and "&" in x:
                E.append(f"{ruta}: los nombres no pueden tener &")
            if "'" in x:
                A.append(f"{ruta}: tiene una comilla simple ' (la app la muestra como ’)")
        elif isinstance(x, list):
            for i, v in enumerate(x):
                texto(v, f"{ruta}[{i}]", clave)
        elif isinstance(x, dict):
            for k, v in x.items():
                texto(v, f"{ruta}.{k}", k)

    if not isinstance(c, dict):
        return ["el archivo no es un objeto JSON"], A

    if not FECHA_AR.match(str(c.get("actualizado", ""))):
        E.append("actualizado: tiene que ser dd/mm/aaaa")
    if "promosActualizado" in c and not FECHA_AR.match(str(c["promosActualizado"])):
        E.append("promosActualizado: tiene que ser dd/mm/aaaa")
    if not MES.match(str(c.get("mes", ""))):
        E.append("mes: tiene que ser aaaa-mm")
    if not (_num(c.get("dolar")) and c["dolar"] > 0):
        E.append("dolar: tiene que ser un número mayor que 0")
    # la dirección del buzón del hogar (la anota el workflow buzon.yml cuando lo publica)
    if "buzon" in c and not (isinstance(c["buzon"], str) and re.match(r"^https://[\w.-]+(/[\w./-]*)?$", c["buzon"])):
        E.append("buzon: tiene que ser una dirección https:// sin parámetros")
    # el link de la app en Google Play: con esto la app ofrece «Invitar a alguien» (ponerlo cuando la app sea pública)
    if "play" in c and not (isinstance(c["play"], str) and re.match(r"^https://play\.google\.com/store/apps/details\?id=[\w.]+$", c["play"])):
        E.append("play: tiene que ser el link de la app en Google Play (https://play.google.com/store/apps/details?id=...)")
    if "rec" in c and not (_num(c["rec"]) and 0 <= c["rec"] <= 200):
        E.append("rec: tiene que ser un número entre 0 y 200")

    # ---------- plataformas ----------
    S = c.get("servicios")
    if not isinstance(S, dict) or len(S) < 5:
        E.append(f"servicios: tienen que ser al menos 5 plataformas (hay {len(S) if isinstance(S, dict) else 0})")
        S = S if isinstance(S, dict) else {}
    for k, v in S.items():
        r = f"servicios.{k}"
        if not ID.match(k):
            E.append(f"{r}: el id solo puede tener letras, números, _ y -")
        if not isinstance(v, dict):
            E.append(f"{r}: tiene que ser un objeto")
            continue
        if not isinstance(v.get("n"), str) or not v["n"].strip():
            E.append(f"{r}.n: falta el nombre")
        if v.get("mon") not in ("ARS", "USD"):
            E.append(f"{r}.mon: tiene que ser ARS o USD")
        P = v.get("planes")
        if not isinstance(P, dict) or not P:
            E.append(f"{r}.planes: no tiene planes")
            P = {}
        for pid, p in P.items():
            if not ID.match(pid):
                E.append(f"{r}.planes.{pid}: id inválido")
            if not isinstance(p, dict):
                E.append(f"{r}.planes.{pid}: tiene que ser un objeto")
                continue
            if not isinstance(p.get("n"), str) or not p["n"].strip():
                E.append(f"{r}.planes.{pid}.n: falta el nombre")
            if not (_num(p.get("m")) and p["m"] > 0):
                E.append(f"{r}.planes.{pid}.m: el precio tiene que ser mayor que 0")
            elif "w" in p and not (_num(p["w"]) and 0 < p["w"] < p["m"]):
                E.append(f"{r}.planes.{pid}.w: el precio de la web tiene que ser mayor que 0 y menor que el precio con impuestos")
            if "p" in p and not (isinstance(p["p"], int) and not isinstance(p["p"], bool) and 1 <= p["p"] <= 10):
                E.append(f"{r}.planes.{pid}.p: las pantallas a la vez tienen que ser un número entero de 1 a 10")
            if "a" in p:
                if not (_num(p.get("m")) and _num(p["a"]) and p["m"] < p["a"] < 12 * p["m"]):
                    E.append(f"{r}.planes.{pid}.a: el precio anual tiene que ser mayor que un mes y menor que 12")
                elif not v.get("anual"):
                    E.append(f"{r}.planes.{pid}.a: hay precio anual pero la plataforma no tiene \"anual\"")
            # aumento anunciado: {"m": precio nuevo con impuestos, "desde": "aaaa-mm-dd"} (y opcional "w" y "a").
            # La app avisa antes a quien la paga o la tiene en el plan, y desde esa fecha usa el precio nuevo.
            if "sube" in p:
                u = p["sube"]
                if not isinstance(u, dict):
                    E.append(f"{r}.planes.{pid}.sube: tiene que ser un objeto")
                else:
                    if not (_num(u.get("m")) and _num(p.get("m")) and u["m"] > p["m"]):
                        E.append(f"{r}.planes.{pid}.sube.m: el precio nuevo tiene que ser mayor que el de hoy")
                    if not (isinstance(u.get("desde"), str) and re.match(r"^\d{4}-\d{2}-\d{2}$", u["desde"]) and _fecha(u["desde"])):
                        E.append(f"{r}.planes.{pid}.sube.desde: tiene que ser aaaa-mm-dd")
                    elif _fecha(u["desde"]).date() <= dt.date.today():
                        A.append(f"{r}.planes.{pid}.sube: la fecha ya pasó (la app ya usa el precio nuevo): pasalo a \"m\" y borrá \"sube\"")
                    if "w" in u and not (_num(u["w"]) and 0 < u["w"] < u.get("m", 0)):
                        E.append(f"{r}.planes.{pid}.sube.w: el precio de la web tiene que ser mayor que 0 y menor que el precio con impuestos")
        b = v.get("baja")
        if b is not None:
            if not isinstance(b, dict):
                E.append(f"{r}.baja: tiene que ser un objeto")
            elif "url" in b and not (isinstance(b["url"], str) and b["url"].startswith("https://")):
                E.append(f"{r}.baja.url: tiene que empezar con https://")
        for q in ("alta", "cuenta"):
            o = v.get(q)
            if o is None:
                continue
            if not isinstance(o, dict):
                E.append(f"{r}.{q}: tiene que ser un objeto")
            elif "url" in o and not (isinstance(o["url"], str) and o["url"].startswith("https://")):
                E.append(f"{r}.{q}.url: tiene que empezar con https://")
        if "anual" in v and v["anual"] not in (1, "cuotas"):
            E.append(f"{r}.anual: tiene que ser 1 (se paga el año) o \"cuotas\" (12 cuotas)")
        if "wIva" in v and v["wIva"] not in (0, 1):
            E.append(f"{r}.wIva: tiene que ser 0 o 1")
        if "via" in v and not isinstance(v["via"], dict):
            E.append(f"{r}.via: tiene que ser un objeto")
    texto(S, "servicios")

    # ---------- lo que se va del catálogo (lo cargamos cada mes de lo que publican los medios) ----------
    SV = c.get("seVan")
    if SV is not None:
        if not isinstance(SV, dict) or not isinstance(SV.get("l"), list):
            E.append("seVan: tiene que ser un objeto con la lista en \"l\"")
        else:
            if not FECHA_AR.match(str(SV.get("actualizado", ""))):
                E.append("seVan.actualizado: tiene que ser dd/mm/aaaa")
            for i, o in enumerate(SV["l"]):
                r = f"seVan.l[{i}]"
                if not isinstance(o, dict):
                    E.append(f"{r}: tiene que ser un objeto"); continue
                if o.get("svc") not in S:
                    E.append(f"{r}.svc: no es una plataforma del catálogo")
                if not (isinstance(o.get("t"), str) and o["t"].strip()):
                    E.append(f"{r}.t: falta el título")
                if not (isinstance(o.get("f"), str) and _fecha(o["f"])):
                    E.append(f"{r}.f: tiene que ser una fecha aaaa-mm-dd")
                if "a" in o and not (isinstance(o["a"], list) and all(isinstance(x, str) and x.strip() for x in o["a"])):
                    E.append(f"{r}.a: tiene que ser una lista de títulos")
            texto(SV, "seVan")

    # ---------- deportes ----------
    D = c.get("deportes", [])
    ids = set()
    if not isinstance(D, list):
        E.append("deportes: tiene que ser una lista")
        D = []
    for i, d in enumerate(D):
        r = f"deportes[{i}]"
        if not isinstance(d, dict):
            E.append(f"{r}: tiene que ser un objeto (hay un elemento vacío o de otro tipo)")
            continue
        if not (isinstance(d.get("id"), str) and ID.match(d["id"])):
            E.append(f"{r}.id: falta o es inválido")
        else:
            ids.add(d["id"])
        if not isinstance(d.get("n"), str) or not d["n"].strip():
            E.append(f"{r}.n: falta el nombre")
        for j, o in enumerate(d.get("op", [])):
            if not isinstance(o, dict):
                E.append(f"{r}.op[{j}]: tiene que ser un objeto")
            elif o.get("svc") is not None and o["svc"] not in S:
                E.append(f"{r}.op[{j}].svc: '{o['svc']}' no está en servicios")
        T = d.get("temp", {})
        if not isinstance(T, dict):
            E.append(f"{r}.temp: tiene que ser un objeto")
            T = {}
        for y, t in T.items():
            ventanas = t if isinstance(t, list) and t and isinstance(t[0], list) else [t]
            for w in ventanas:
                a = _fecha(w[0]) if isinstance(w, list) and len(w) >= 2 else None
                b2 = _fecha(w[1]) if isinstance(w, list) and len(w) >= 2 else None
                if not a or not b2:
                    E.append(f"{r}.temp.{y}: tiene que ser [desde, hasta] con fechas aaaa-mm-dd")
                elif b2 < a:
                    E.append(f"{r}.temp.{y}: la fecha final es anterior a la inicial")
    texto(D, "deportes")

    # ---------- eventos ----------
    V = c.get("eventos", [])
    if not isinstance(V, list):
        E.append("eventos: tiene que ser una lista")
        V = []
    for i, e in enumerate(V):
        r = f"eventos[{i}]"
        if not isinstance(e, dict):
            E.append(f"{r}: tiene que ser un objeto (hay un elemento vacío o de otro tipo)")
            continue
        if e.get("dep") not in ids:
            E.append(f"{r}.dep: '{e.get('dep')}' no es un deporte del catálogo")
        a, b2 = _fecha(e.get("ini")), _fecha(e.get("fin"))
        if not a or not b2:
            E.append(f"{r}: ini y fin tienen que ser fechas con hora (aaaa-mm-ddThh:mm:ssZ)")
        elif b2 < a:
            E.append(f"{r}: fin es anterior a ini")
    texto(V, "eventos")

    # ---------- el resto ----------
    R = c.get("reglas", {})
    if not isinstance(R, dict):
        E.append("reglas: tiene que ser un objeto")
    else:
        for k, v in R.items():
            if not _num(v):
                E.append(f"reglas.{k}: tiene que ser un número")
    if "samsung" in c and not (isinstance(c["samsung"], list) and all(isinstance(x, (str, int)) for x in c["samsung"])):
        E.append("samsung: tiene que ser una lista de ids")
    if "apps" in c:
        if not isinstance(c["apps"], dict) or not all(isinstance(L, list) and all(isinstance(x, str) for x in L) for L in c["apps"].values()):
            E.append("apps: tiene que ser un objeto con listas de textos")
    if "tmdb" in c and not isinstance(c["tmdb"], dict):
        E.append("tmdb: tiene que ser un objeto")
    return E, A


def main(argv):
    rutas = argv[1:] or ["docs/catalogo.json"]
    mal = False
    for ruta in rutas:
        try:
            with open(ruta, encoding="utf-8") as f:
                c = json.load(f)
        except Exception as e:
            print(f"{ruta}: no se puede leer ({type(e).__name__}: {e})")
            mal = True
            continue
        E, A = validar(c)
        for a in A:
            print(f"{ruta}: aviso: {a}")
        if E:
            mal = True
            print(f"{ruta}: {len(E)} problema(s)")
            for e in E:
                print(f"  - {e}")
        else:
            print(f"{ruta}: OK")
    return 1 if mal else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))

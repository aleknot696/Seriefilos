#!/usr/bin/env python3
"""Chequeo diario de los servicios de los que depende Mirá+.

Prueba que cada servicio externo responda y que los datos sigan teniendo la forma
que la app espera. Escribe un resumen en chequeo.md y termina con error si algo falla
(el workflow abre un issue y GitHub manda el mail).
"""
import datetime as dt
import json
import os
import sys
import urllib.parse
import urllib.request

HOY = dt.date.today()
AÑO = HOY.year
UA = {"User-Agent": "MiraMas-chequeo/1.0 (+https://github.com/aleknot696/Seriefilos)"}
resultados = []  # (nombre, ok, detalle, grave)


def pedir(url, datos=None, cab=None):
    req = urllib.request.Request(url, data=datos, headers={**UA, **(cab or {})})
    with urllib.request.urlopen(req, timeout=25) as r:
        return json.loads(r.read().decode("utf-8"))


def chequeo(nombre, grave=True):
    def deco(f):
        try:
            det = f()
            resultados.append((nombre, True, det or "ok", grave))
        except Exception as e:  # cualquier error cuenta como falla
            resultados.append((nombre, False, f"{type(e).__name__}: {e}", grave))
        return f
    return deco


def exige(cond, msg):
    if not cond:
        raise AssertionError(msg)


@chequeo("Catálogo (precios, dólar y reglas)")
def _():
    c = pedir("https://raw.githubusercontent.com/aleknot696/Seriefilos/main/docs/catalogo.json")
    S = c.get("servicios") or {}
    exige(len(S) >= 5, f"solo {len(S)} plataformas")
    for k, v in S.items():
        planes = v.get("planes") or {}
        exige(planes, f"{k} sin planes")
        for pid, p in planes.items():
            exige(isinstance(p.get("m"), (int, float)) and p["m"] > 0, f"{k}: precio inválido en el plan {pid}")
    import validar_catalogo  # mismo revisor que corre al subir el catálogo
    errores, _ = validar_catalogo.validar(c)
    exige(not errores, f"el catálogo tiene {len(errores)} problema(s): " + "; ".join(errores[:4]))
    exige(float(c.get("dolar") or 0) > 0, "sin dólar")
    d, m, a = (int(x) for x in str(c.get("actualizado", "")).split("/"))
    dias = (HOY - dt.date(a, m, d)).days
    exige(dias <= 35, f"los precios tienen {dias} días sin actualizar (último: {c.get('actualizado')})")
    return f"{len(S)} plataformas, dólar {c['dolar']}, actualizado hace {dias} días"


def espn(liga):
    j = pedir(f"https://site.api.espn.com/apis/site/v2/sports/{liga}/scoreboard")
    exige(isinstance(j.get("events"), list), "no viene la lista 'events'")
    for e in j["events"][:5]:
        exige(e.get("date"), "evento sin 'date'")
        co = (e.get("competitions") or [{}])[0].get("competitors") or []
        exige(co, "evento sin 'competitors'")
        if not liga.startswith("mma"):
            exige(all((x.get("team") or {}).get("displayName") for x in co), "equipo sin nombre")
            exige(all(x.get("homeAway") in ("home", "away") for x in co), "falta local/visitante")
    return f"{len(j['events'])} eventos en la fecha"


for liga, nom in [("soccer/uefa.champions", "Champions"), ("soccer/eng.1", "Premier League"),
                  ("soccer/conmebol.libertadores", "Libertadores"), ("basketball/nba", "NBA"),
                  ("football/nfl", "NFL"), ("mma/ufc", "UFC")]:
    chequeo(f"ESPN · {nom}")(lambda liga=liga: espn(liga))


@chequeo("MotoGP (calendario oficial)")
def _():
    L = pedir(f"https://api.motogp.pulselive.com/motogp/v1/events?seasonYear={AÑO}")
    exige(isinstance(L, list) and L, "no viene una lista de eventos")
    gps = [e for e in L if e.get("kind") == "GP"]
    exige(gps, "no hay ningún evento con kind=GP")
    for e in gps:
        exige(e.get("date_start") and e.get("name"), "GP sin fecha o nombre")
        exige(isinstance(e.get("broadcasts"), list), "GP sin lista 'broadcasts'")
    con = [b for e in gps for b in e["broadcasts"] if (b.get("category") or {}).get("acronym") == "MGP"]
    if con:
        exige(any(b.get("kind") == "RACE" for b in con), "las sesiones ya no traen kind=RACE")
    return f"{len(gps)} Grandes Premios, {len(con)} sesiones de MotoGP con horario"


@chequeo("Fórmula 1 (OpenF1)")
def _():
    L = pedir(f"https://api.openf1.org/v1/sessions?year={AÑO}")
    exige(isinstance(L, list) and L, "sin sesiones")
    exige(all(x.get("date_start") and x.get("session_name") for x in L[:10]), "sesión sin fecha o nombre")
    exige(any(x.get("session_name") == "Race" for x in L), "no hay ninguna sesión 'Race'")
    return f"{len(L)} sesiones"


@chequeo("TVmaze (búsqueda y fichas de series)")
def _():
    L = pedir("https://api.tvmaze.com/search/shows?q=" + urllib.parse.quote("breaking bad"))
    exige(L and (L[0].get("show") or {}).get("id"), "la búsqueda no devuelve series")
    s = pedir("https://api.tvmaze.com/shows/169?embed[]=episodes&embed[]=seasons")
    exige(s.get("name") and s.get("status"), "ficha sin nombre o estado")
    eps = (s.get("_embedded") or {}).get("episodes") or []
    exige(len(eps) > 50 and eps[0].get("season") and eps[0].get("runtime") is not None, "episodios incompletos")
    exige((pedir("https://api.tvmaze.com/lookup/shows?imdb=tt0903747") or {}).get("id") == 169, "la búsqueda por IMDb no coincide")
    return f"{len(eps)} episodios de prueba"


@chequeo("TMDB (mejor puntuadas por plataforma)", grave=False)
def _():
    k = os.environ.get("TMDB_KEY")
    if not k:
        return "sin clave TMDB_KEY: no se prueba"
    j = pedir(f"https://api.themoviedb.org/3/discover/tv?api_key={k}&watch_region=AR&with_watch_providers=8&sort_by=vote_average.desc&vote_count.gte=500")
    exige(isinstance(j.get("results"), list) and j["results"], "sin resultados para Netflix en Argentina")
    return f"{len(j['results'])} series"


@chequeo("AniList (anime)")
def _():
    q = json.dumps({"query": "query($id:Int){Media(id:$id){id title{romaji} relations{edges{relationType}}}}", "variables": {"id": 16498}}).encode()
    j = pedir("https://graphql.anilist.co", q, {"Content-Type": "application/json", "Accept": "application/json"})
    exige(((j.get("data") or {}).get("Media") or {}).get("id") == 16498, "no devuelve la serie de prueba")
    return "ok"


@chequeo("Wikidata (búsqueda por nombre en castellano)", grave=False)
def _():
    j = pedir("https://www.wikidata.org/w/api.php?format=json&action=wbsearchentities&type=item&limit=5&language=es&search=" + urllib.parse.quote("La casa de papel"))
    exige(j.get("search"), "sin resultados")
    return f"{len(j['search'])} resultados"


# ===== resumen =====
fallas = [r for r in resultados if not r[1] and r[3]]
avisos = [r for r in resultados if not r[1] and not r[3]]
lineas = [f"# Chequeo de servicios · {HOY.strftime('%d/%m/%Y')}", ""]
lineas.append("**Todo funciona.**" if not fallas and not avisos else f"**{len(fallas)} con problemas, {len(avisos)} avisos.**")
lineas += ["", "| Servicio | Estado | Detalle |", "| --- | --- | --- |"]
for n, ok, det, grave in resultados:
    lineas.append(f"| {n} | {'✅' if ok else ('❌' if grave else '⚠️')} | {det.replace('|', '/')} |")
txt = "\n".join(lineas) + "\n"
open("chequeo.md", "w", encoding="utf-8").write(txt)
print(txt)
sys.exit(1 if fallas else 0)

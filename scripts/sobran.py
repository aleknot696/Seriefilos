#!/usr/bin/env python3
"""Lista completa de series de cada plataforma en Argentina, con cuántos capítulos tienen.

La usa "Te sobran X días" en Mirá+: con esta lista muestra todas las series que entran en esos días
(antes solo miraba unas 90 de las más vistas). Se arma una vez por semana desde TMDB y queda en
docs/sobran/<plataforma>.json, que la app baja de GitHub (no hace falta una APK nueva).

Formato de cada archivo:
  {"v":1,"actualizado":"AAAA-MM-DD","svc":"netflix","n":1234,
   "s":[[tmdb_id, nombre, poster, capítulos, temporadas, puntaje*10, votos, año, terminada], ...]}
en orden de popularidad (la primera es la más vista).

Si TMDB no responde o trae muchas menos que la vez anterior, deja la lista anterior y sale con error
(llega el mail de GitHub).
"""
import concurrent.futures as cf
import json
import os
import sys
import time
import urllib.parse
import urllib.request

KEY = os.environ.get('TMDB_KEY', '')
API = 'https://api.themoviedb.org/3'
RAIZ = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DEST = os.path.join(RAIZ, 'docs', 'sobran')
# las mismas que la app (TPROV0); el catálogo puede cambiarlas con "tmdb"
PROV = {'netflix': 8, 'disney': 337, 'prime': 119, 'appletv': 350, 'crunchyroll': 283, 'paramount': 531, 'hbo': 1899}
# noticias, talk shows, reality y series para chicos: no son "series que entran" (igual que en la app)
SIN_GENEROS = '10763|10767|10764|10762'


def pedir(ruta, **q):
    q['api_key'] = KEY
    url = API + ruta + '?' + urllib.parse.urlencode(q)
    for intento in range(6):
        try:
            with urllib.request.urlopen(urllib.request.Request(url, headers={'Accept': 'application/json'}), timeout=20) as r:
                return json.load(r)
        except urllib.error.HTTPError as e:
            if e.code == 404:
                return None
            time.sleep(2 + intento * 3 if e.code == 429 else 1 + intento)
        except Exception:
            time.sleep(1 + intento)
    return None


def lista(pid):
    """Todas las series de esa plataforma en Argentina (por suscripción), de la más vista a la menos."""
    vistos, out, pag, tot = set(), [], 1, 1
    while pag <= tot and pag <= 500:
        j = pedir('/discover/tv', language='es-AR', watch_region='AR', with_watch_monetization_types='flatrate',
                  with_watch_providers=pid, without_genres=SIN_GENEROS, sort_by='popularity.desc', page=pag)
        if not j:
            if pag == 1:
                return None
            break
        tot = int(j.get('total_pages') or 1)
        for z in j.get('results') or []:
            if z['id'] not in vistos:
                vistos.add(z['id'])
                out.append(z)
        pag += 1
    return out


def detalle(z, previo):
    """Capítulos y temporadas. Una serie terminada no cambia: se reusa lo de la semana anterior."""
    p = previo.get(z['id'])
    if p and p[8]:
        return p[3], p[4], 1
    j = pedir('/tv/%d' % z['id'], language='es-AR')
    if not j:
        return (p[3], p[4], p[8]) if p else (0, 0, 0)
    fin = 1 if j.get('status') in ('Ended', 'Canceled') else 0
    return int(j.get('number_of_episodes') or 0), int(j.get('number_of_seasons') or 0), fin


def plataforma(svc, pid):
    ruta = os.path.join(DEST, svc + '.json')
    previo, n0 = {}, 0
    if os.path.exists(ruta):
        try:
            v = json.load(open(ruta, encoding='utf-8'))
            previo = {x[0]: x for x in v.get('s') or []}
            n0 = len(previo)
        except Exception:
            pass
    L = lista(pid)
    if not L:
        return svc, 'TMDB no respondió', False
    with cf.ThreadPoolExecutor(12) as ex:
        det = list(ex.map(lambda z: detalle(z, previo), L))
    s = []
    for z, (eps, temps, fin) in zip(L, det):
        if not eps:
            continue
        nombre = (z.get('name') or z.get('original_name') or '').strip()
        if not nombre:
            continue
        s.append([z['id'], nombre, z.get('poster_path') or '', eps, temps, round(float(z.get('vote_average') or 0) * 10),
                  int(z.get('vote_count') or 0), (z.get('first_air_date') or '')[:4], fin])
    if n0 and len(s) < n0 * 0.6:
        return svc, 'trajo %d series y la vez anterior %d: dejo la lista anterior' % (len(s), n0), False
    out = {'v': 1, 'actualizado': time.strftime('%Y-%m-%d'), 'svc': svc, 'n': len(s), 's': s}
    tmp = ruta + '.tmp'
    with open(tmp, 'w', encoding='utf-8') as f:
        json.dump(out, f, ensure_ascii=False, separators=(',', ':'))
    os.replace(tmp, ruta)
    return svc, '%d series' % len(s), True


def main():
    if not KEY:
        print('Falta TMDB_KEY')
        return 1
    os.makedirs(DEST, exist_ok=True)
    prov = dict(PROV)
    try:
        cat = json.load(open(os.path.join(RAIZ, 'docs', 'catalogo.json'), encoding='utf-8'))
        prov.update({k: int(v) for k, v in (cat.get('tmdb') or {}).items() if v})
    except Exception:
        pass
    mal = 0
    for svc, pid in prov.items():
        svc, txt, ok = plataforma(svc, pid)
        print(('OK  ' if ok else 'MAL ') + svc + ': ' + txt)
        mal += 0 if ok else 1
    return 1 if mal else 0


if __name__ == '__main__':
    sys.exit(main())

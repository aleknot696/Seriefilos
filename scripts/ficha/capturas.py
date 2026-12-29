# Capturas de la ficha: estado con series inventadas y carátulas propias (art/), en un celular de 390 px a 2x
import sys, json, re, copy, os
sys.path.insert(0, '/home/claude/qa')
import h as H
from playwright.sync_api import sync_playwright
ART = '/home/claude/work/store2/art/'
HOY = '2026-12-29'
# id -> (nombre, carátula); plataforma del mock: NETS[i%6] (0 Netflix, 1 HBO, 2 Disney+, 3 Apple TV+, 4 Prime, 5 Paramount+)
SER = {300: ('Bajo la Niebla', 'niebla'), 306: ('La Herencia de los Vélez', 'herencia'), 303: ('El Clan de los Ciervos', 'ciervos'),
       312: ('El Sótano de la Calle 4', 'sotano'), 314: ('Recuerdos de Plástico', 'plastico'), 316: ('Marea Alta', 'marea'),
       246: ('Orbital 9', 'orbital'), 255: ('Sombras en el Sur', 'sombras'), 264: ('México Bizarro', 'bizarro'), 258: ('Los Días de Mayo', 'mayo')}
_show = H.show
def show(i):
    s = _show(i)
    if i in SER: s['name'] = SER[i][0]; s['summary'] = '<p>Una serie inventada para mostrar Mirá+.</p>'
    return s
H.show = show
def img(i): return 'https://image.tmdb.org/t/p/w185/p%d.jpg' % i
def vistos(i, s, n): return H.ep(i, s, n) if False else None
def ep(i, s, n): return i * 1000 + s * 100 + n
def vis(i, hs, hn=8): return [ep(i, s, n) for s in range(1, hs + 1) for n in range(1, (hn if s == hs else 8) + 1)]
def estado():
    return {
        "subs": [
            {"svc": "netflix", "plan": "estandar", "rot": True, "alta": "2026-12-28", "baja": True},
            {"svc": "appletv", "plan": "mensual", "rot": True, "pausa": True},
            {"svc": "disney", "plan": "estandar", "rot": True, "pausa": True},
            {"svc": "prime", "plan": "unico", "rot": True, "pausa": True},
        ],
        "watch": [
            {"id": "w1", "t": SER[300][0], "svc": "netflix", "tvm": 300, "tmdb": 300, "img": img(300), "ahora": True, "vistos": vis(300, 1, 5)},
            {"id": "w2", "t": SER[306][0], "svc": "netflix", "tvm": 306, "tmdb": 306, "img": img(306), "ahora": True, "vistos": vis(306, 2, 2)},
            {"id": "w3", "t": SER[303][0], "svc": "appletv", "tvm": 303, "tmdb": 303, "img": img(303), "vistos": vis(303, 1, 3)},
            {"id": "w4", "t": SER[312][0], "svc": "netflix", "tvm": 312, "tmdb": 312, "img": img(312)},
            {"id": "w5", "t": SER[314][0], "svc": "disney", "tvm": 314, "tmdb": 314, "img": img(314)},
            {"id": "w6", "t": SER[316][0], "svc": "prime", "tvm": 316, "tmdb": 316, "img": img(316)},
        ],
        "series": [
            {"id": "s1", "t": SER[246][0], "svc": "netflix", "ult": 3, "tvm": 246, "img": img(246), "prox": None},
            {"id": "s2", "t": SER[255][0], "svc": "appletv", "ult": 3, "tvm": 255, "img": img(255), "prox": None},
            {"id": "s3", "t": SER[264][0], "svc": "netflix", "ult": 3, "tvm": 264, "img": img(264), "prox": None},
            {"id": "s4", "t": SER[258][0], "svc": "netflix", "ult": 3, "tvm": 258, "img": img(258), "prox": None},
        ],
        "pelis": [],
        "aviso": 7, "avisoEstreno": 7, "dolarManual": 0, "intro": False, "notifOk": True,
        "plan": {"cfg": True, "sim": 2, "ritmo": 1, "resp": "22:00", "aviso": True, "log": {}, "dos": {}, "desde": "2026-12-01"},
        "tips": {"todo": 1},
    }
def hogar():
    import time
    d = estado(); now = int(time.mktime(time.strptime(HOY + ' 09:40', '%Y-%m-%d %H:%M')) * 1000)
    for x in d['subs']: x['paga'] = 'a000000000000001'
    d['subs'][2]['paga'] = 'b000000000000002'
    sp = {x['svc']: {'d': copy.deepcopy(x), 'v': 1} for x in d['subs']}
    def miembro(w, ts):
        return {'w': w, 's': [], 'p': [], 'sub': [], 'r': {'sim': 1, 'ritmo': 1, 'dos': {}}, 'e': {}, 'o': {}, 'dp': {'d': [], 'o': {}, 'n': {}},
                'hg': {'ts': ts, 'sa': 0, 'ex': 1, 'ok': 1, 'adm': {}, 'fuera': {}, 'sp': {}}}
    juli = [{'id': 'j1', 't': SER[316][0], 'svc': 'prime', 'tvm': 316, 'img': img(316), 'ahora': True, 'prog': {'v': 3, 't': 21, 's': 1}},
            {'id': 'j2', 't': SER[314][0], 'svc': 'disney', 'tvm': 314, 'img': img(314), 'prog': {'v': 0, 't': 21, 's': 1}}]
    tomi = [{'id': 't1', 't': SER[312][0], 'svc': 'netflix', 'tvm': 312, 'img': img(312), 'ahora': True, 'prog': {'v': 6, 't': 21, 's': 1}}]
    d['hogar'] = {'h': 'a1b2c3d4e5f60718', 'k': 'Q2xhdmVEZVBydWViYV9fX19fX19fX19fX19fX19fXzA', 'yo': 'a000000000000001', 'n': 'Nico', 'ts': 1, 'sa': 1, 'ex': 1, 'spOk': 1,
                  'adm': {}, 'fuera': {}, 'sp': sp, 'desde': '2026-12-01',
                  'm': {'b000000000000002': {'n': 'Juli', 'v': 5, 't': now, 'd': miembro(juli, 2)}, 'c000000000000003': {'n': 'Tomi', 'v': 3, 't': now - 3600000, 'd': miembro(tomi, 3)}}}
    return d
def ruta(r):
    u = r.request.url
    m = re.search(r'/shows/(\d+)/images', u)
    if m:
        return r.fulfill(status=200, content_type='application/json', body=json.dumps([{"type": "background", "main": True, "resolutions": {"original": {"url": "https://static.tvmaze.com/bg%s.jpg" % m.group(1)}}}]), headers={'access-control-allow-origin': '*'})
    m = re.search(r'/(p|bg|b)(\d+)\.jpg', u)
    if m and int(m.group(2)) in SER:
        k = SER[int(m.group(2))][1] + ('' if m.group(1) == 'p' else '_b')
        return r.fulfill(status=200, content_type='image/png', body=open(ART + k + '.png', 'rb').read(), headers={'access-control-allow-origin': '*'})
    return H.route(r)
def abrir(p, est, extra=''):
    H.HOY[0] = HOY
    b = p.chromium.launch(executable_path='/usr/bin/google-chrome', args=['--disable-gpu'])
    ctx = b.new_context(viewport={'width': 390, 'height': 655}, device_scale_factor=2, user_agent='Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36')
    pg = ctx.new_page(); errs = []
    pg.on('pageerror', lambda e: errs.append(str(e)[:300]))
    pg.route('**/*', ruta)
    pg.clock.install(time=HOY + 'T10:00:00')
    pg.add_init_script('window.__PLXOFF=1'); pg.add_init_script(H.STUB_NATIVO)
    if extra: pg.add_init_script(extra)
    pg.add_init_script('if(!sessionStorage.ok){sessionStorage.ok=1;localStorage.setItem("seriefilos:v1",' + json.dumps(json.dumps(est)) + ');localStorage.setItem("seriefilos:cat",' + json.dumps(H.CAT) + ')}')
    pg.goto('http://app/index.html#inicio'); pg.wait_for_timeout(4000)
    return b, pg, errs
def foto(pg, n, js=None, espera=1800):
    if js: pg.evaluate(js); pg.wait_for_timeout(espera)
    pg.evaluate("()=>{const t=document.getElementById('toast');if(t)t.classList.remove('on')}")
    pg.wait_for_timeout(300)
    pg.screenshot(path='/home/claude/work/store2/raw/' + n + '.png')
if __name__ == '__main__':
    solo = sys.argv[1:] 
    with sync_playwright() as p:
        b, pg, errs = abrir(p, estado())
        foto(pg, 'inicio', "()=>{location.hash='inicio';scrollTo(0,0)}")
        foto(pg, 'vuelven', "()=>{location.hash='vuelven';scrollTo(0,0)}")
        foto(pg, 'milista', "()=>{location.hash='paraver';setTimeout(()=>{const e=document.querySelector('.pvsrch');scrollTo(0,e.getBoundingClientRect().top+scrollY-12)},500)}")
        foto(pg, 'plan', "()=>{S.pvTab='plan';location.hash='plan';scrollTo(0,0)}")
        foto(pg, 'hoy', "()=>{location.hash='hoy';setTimeout(()=>{const e=document.querySelector('.card.hoy');scrollTo(0,e.getBoundingClientRect().top+scrollY-14);[...document.querySelectorAll('[data-hoyp]')].forEach((b,i)=>{for(let k=0;k<(i?1:2);k++)b.click()})},500)}")
        print('errores:', errs[:4]); b.close()
        b, pg, errs = abrir(p, hogar())
        foto(pg, 'hogar', "()=>{S.aj='hogar';location.hash='ajustes'}", 1500)
        foto(pg, 'hogarplan', "()=>{S.pvTab='plan';location.hash='plan';scrollTo(0,0)}")
        print('errores:', errs[:4]); b.close()

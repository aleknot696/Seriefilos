# Capturas de la ficha (enero 2027): el número del ahorro primero, cuándo pausar, la tele, lo que ya ahorraste, el plan, Vuelven y el hogar.
# Usa las series y carátulas inventadas de capturas.py. Salida: /home/claude/work/store3/raw/*.png (390 px a 2x)
import sys, os, json, copy, time
sys.path.insert(0, os.path.dirname(__file__))
import capturas as C
from playwright.sync_api import sync_playwright
OUT = '/home/claude/work/store3/raw/'
os.makedirs(OUT, exist_ok=True)
C.HOY = '2027-01-02'
TIPS = {k: 1 for k in ('lista', 'plataformas', 'plan', 'sobran', 'vuelven', 'descubrir', 'ahorro', 'todo')}
def foto(pg, n, js=None, espera=1800):
    if js: pg.evaluate(js); pg.wait_for_timeout(espera)
    pg.evaluate("()=>{const t=document.getElementById('toast');if(t)t.classList.remove('on');const g=document.getElementById('guia');if(g)g.remove()}")
    pg.wait_for_timeout(300)
    pg.screenshot(path=OUT + n + '.png')
def base():
    d = C.estado(); d['tips'] = dict(TIPS); d['ob'] = 1; d['obF'] = '2026-09-20'; d['sugNo'] = {'vuelven': 1, 'tele': 1, 'hogar': 1, 'dep': 1}
    d['plan']['desde'] = '2026-09-20'
    return d
def conAhorro():
    d = base()
    d['ahor'] = {'k0': '2026-09', 'm': {'2026-10': {'prime': 12239}, '2026-11': {'hbo': 20487}, '2026-12': {'disney': 15999}},
                 'p': {'2026-09': ['prime', 'hbo', 'disney', 'netflix'], '2026-10': ['hbo', 'disney', 'netflix'], '2026-11': ['disney', 'netflix'], '2026-12': ['netflix']},
                 'b': {'prime': '2026-09', 'hbo': '2026-09', 'disney': '2026-09', 'netflix': '2026-09'}}
    d['subs'].append({'svc': 'hbo', 'plan': 'estandar', 'rot': True, 'pausa': True})
    d['subs'][0] = {'svc': 'netflix', 'plan': 'estandar', 'rot': True, 'alta': '2026-12-28'}
    return d
if __name__ == '__main__':
    with sync_playwright() as p:
        # 1. el número, en la guía: las plataformas que pagás y cuánto ahorrás rotándolas
        d = base(); d['subs'] = [{'svc': s, 'plan': pl, 'rot': True} for s, pl in (('netflix', 'estandar'), ('disney', 'estandar'), ('hbo', 'estandar'), ('prime', 'unico'))]
        d['watch'] = []; d['ob'] = 0
        b, pg, errs = C.abrir(p, d)
        foto(pg, '1_numero', "()=>{S.arr={p:0,q:'',res:null,busy:false,num:true};location.hash='arr';render();scrollTo(0,0)}")
        foto(pg, '1b_lista', "()=>{S.arr.num=false;render();scrollTo(0,0)}")
        print('errores 1:', errs[:3]); b.close()
        # 2. cuándo pausar y 4. lo que ya ahorraste (Inicio)
        b, pg, errs = C.abrir(p, conAhorro())
        foto(pg, '4_ahorro', "()=>{location.hash='inicio';render();scrollTo(0,0)}")
        foto(pg, '4b_detalle', "()=>{location.hash='ahorro';render();scrollTo(0,0)}")
        foto(pg, '2_pausar', "()=>{location.hash='inicio';render();setTimeout(()=>{const e=[...document.querySelectorAll('#view .card h2')].find(h=>/Lo próximo|Ahora estás viendo/.test(h.textContent));if(e)scrollTo(0,e.getBoundingClientRect().top+scrollY-14)},400)}")
        foto(pg, '5_plan', "()=>{S.pvTab='plan';location.hash='plan';scrollTo(0,0)}")
        foto(pg, '6_vuelven', "()=>{location.hash='vuelven';scrollTo(0,0)}")
        print('errores 2:', errs[:3]); b.close()
        # 3. la tele: en vivo, con el capítulo exacto
        d = base(); d['teles'] = {'192.168.0.60': {'marca': 'Google TV', 'nombre': 'Tele del living', 'casa': True, 'usar': True, 'id': 't1', 'reg': 'k'}}; d['telesV'] = 2; d['teleGtv'] = 1; d['regOff'] = False
        ahora = int(time.mktime(time.strptime(C.HOY + ' 10:00', '%Y-%m-%d %H:%M')) * 1000)
        b, pg, errs = C.abrir(p, d, "window.__TLESP={regLeer:()=>new Promise(()=>{}),wifi:async()=>({on:true,conectado:true})};")
        pg.evaluate("()=>{S.aj='tele';location.hash='ajustes';render();scrollTo(0,0)}"); pg.wait_for_timeout(1500)
        foto(pg, '3_tele', """()=>{D.teleGtv=1;const n=Date.now();S.reg=Object.assign(S.reg||{},{activo:true,corre:true,vent:true,lejos:false,vivos:[{id:'t1',tipo:'google',app:'netflix',desde:n-34*6e4,visto:n,mdOk:true,tit:'Bajo la Niebla · T1·E6',rep:29*6e4,repDesde:n-4*6e4}]});
          const e=document.getElementById('vivo');if(e)e.outerHTML=vVivo();else render();scrollTo(0,0)}""", 1500)
        print('errores 3:', errs[:3]); b.close()
        # 7. el hogar
        h = C.hogar(); h['tips'] = dict(TIPS); h['ob'] = 1; h['obF'] = '2026-09-20'; h['sugNo'] = {'vuelven': 1, 'tele': 1, 'hogar': 1, 'dep': 1}
        b, pg, errs = C.abrir(p, h)
        foto(pg, '7_hogar', "()=>{S.aj='hogar';location.hash='ajustes'}", 1500)
        print('errores 7:', errs[:3]); b.close()
    print('ok')

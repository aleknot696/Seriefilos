# Capturas de 1080x1920 para la ficha (enero 2027): título + celular con la app (las crudas salen de capturas2.py)
import base64
from playwright.sync_api import sync_playwright
R='/home/claude/work/store3/raw/'
def b64(p): return 'data:image/png;base64,'+base64.b64encode(open(p,'rb').read()).decode()
ICON=b64('/home/claude/seriefilos/store/icon-512.png')
L=[('1_numero','Sabé cuánto <em>te ahorrás</em>','Elegí las plataformas que pagás y al toque ves cuánto ahorrás rotándolas'),
   ('2_pausar','Te aviso <em>cuándo pausar</em>','Y cuándo activar cada plataforma, según lo que estás viendo'),
   ('3_tele','Marca sola lo que <em>ves en la tele</em>','Con LG, Samsung, Google TV y Roku, dentro de tu casa'),
   ('4b_detalle','Mirá cuánto <em>ya ahorraste</em>','Mes por mes, y lo podés compartir'),
   ('5_plan','Un plan <em>a tu medida</em>','Qué activar, por cuánto tiempo y cuándo terminás cada serie'),
   ('6_vuelven','Sabé cuándo <em>vuelven tus series</em>','Te aviso cuando confirman temporada y el día del estreno'),
   ('7_hogar','Un solo plan para <em>toda la casa</em>','Cada uno en su celular, y la app reparte las cuentas')]
CSS="""*{margin:0;box-sizing:border-box}body{width:1080px;height:1920px;overflow:hidden;background:radial-gradient(circle at 85% 0%,#2a2410 0%,#0b0b0b 45%);font-family:'DejaVu Sans',sans-serif;color:#fff;position:relative}
.lg{position:absolute;left:80px;top:84px;display:flex;align-items:center;gap:22px}.lg img{width:96px;height:96px;border-radius:24px}.lg b{font-size:58px;font-weight:700}.lg b i{font-style:normal;color:#ffd23f}
h1{position:absolute;left:80px;right:70px;top:232px;font-size:76px;line-height:1.12;font-weight:700;letter-spacing:-1px}h1 em{font-style:normal;color:#ffd23f}
p{position:absolute;left:80px;right:90px;font-size:38px;line-height:1.35;color:#bdbdbd}
.ph{position:absolute;left:140px;width:800px;border:14px solid #2b2b2b;border-radius:72px;overflow:hidden;background:#000;box-shadow:0 30px 80px rgba(0,0,0,.6),0 0 0 2px #3a3a3a}
.ph img{display:block;width:772px}"""
with sync_playwright() as pw:
    b=pw.chromium.launch(executable_path='/usr/bin/google-chrome',args=['--disable-gpu'])
    pg=b.new_page(viewport={'width':1080,'height':1920})
    for i,(k,t,s) in enumerate(L,1):
        pg.set_content('<html><head><style>'+CSS+'</style></head><body><div class="lg"><img src="'+ICON+'"><b>Mirá<i>+</i></b></div><h1 id="h">'+t+'</h1><p id="s">'+s+'</p><div class="ph" id="ph"><img src="'+b64(R+k+'.png')+'"></div></body></html>')
        pg.evaluate("()=>{const h=document.getElementById('h'),s=document.getElementById('s'),ph=document.getElementById('ph');s.style.top=(h.offsetTop+h.offsetHeight+22)+'px';ph.style.top='590px'}")
        pg.wait_for_timeout(200)
        pg.screenshot(path='/home/claude/work/store3/captura-%d.png'%i)
    b.close()
print('ok')

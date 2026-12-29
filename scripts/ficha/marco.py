# Capturas de 1080x1920 para la ficha: título + celular con la app
import base64
from playwright.sync_api import sync_playwright
R='/home/claude/work/store2/raw/'
def b64(p): return 'data:image/png;base64,'+base64.b64encode(open(p,'rb').read()).decode()
ICON=b64('/home/claude/seriefilos/store/icon-512.png')
L=[('inicio','Pagá solo lo que <em>mirás</em>','Te aviso cuándo activar cada plataforma y cuándo darte de baja'),
   ('vuelven','Sabé cuándo <em>vuelven tus series</em>','Cuenta regresiva y aviso el día del estreno'),
   ('plan','Un plan <em>a tu medida</em>','Qué plataforma activar, por cuánto tiempo y cuándo terminás cada serie'),
   ('hoy','Marcá lo que viste <em>con un toque</em>','Desde la notificación o en la app'),
   ('milista','Todo lo que querés ver, <em>en un lugar</em>','Buscá y agregá series y películas de todas las plataformas'),
   ('hogar','Un solo plan para <em>toda la casa</em>','Cada uno en su celular, sincronizados por Wi-Fi o por internet')]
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
        pg.screenshot(path='/home/claude/work/store2/captura-%d.png'%i)
    b.close()
print('ok')

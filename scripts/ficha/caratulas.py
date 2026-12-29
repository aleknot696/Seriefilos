# Carátulas inventadas (series ficticias) para las capturas de la ficha: HTML/CSS -> PNG
import random
from playwright.sync_api import sync_playwright
random.seed(7)
def stars(n,w,h):
    return ''.join('<i style="left:%dpx;top:%dpx;width:%dpx;height:%dpx;opacity:%.2f"></i>'%(random.randint(0,w),random.randint(0,h),s,s,random.random()*0.8+0.2) for s in [random.choice([1,1,2,2,3]) for _ in range(n)])
CSS="""*{margin:0;box-sizing:border-box}body{width:%dpx;height:%dpx;overflow:hidden;position:relative;font-family:'DejaVu Serif',serif}
.t{position:absolute;left:0;right:0;text-align:center;color:#fff;letter-spacing:1px;text-shadow:0 2px 12px rgba(0,0,0,.6)}
.s{position:absolute;left:0;right:0;text-align:center;color:rgba(255,255,255,.75);font:600 13px 'DejaVu Sans',sans-serif;letter-spacing:4px}
i{position:absolute;background:#fff;border-radius:50%%}.ab{position:absolute}"""
P={
'niebla':("linear-gradient(180deg,#1d3b44 0%,#5f8a8f 45%,#c9d6d2 70%,#33504f 100%)",
  '<div class="ab" style="left:-40px;right:-40px;bottom:120px;height:220px;background:linear-gradient(0deg,rgba(220,230,228,.95),rgba(220,230,228,0));filter:blur(6px)"></div>'
  '<div class="ab" style="left:150px;bottom:170px;width:90px;height:260px;background:#14262b;clip-path:polygon(50% 0,100% 100%,0 100%)"></div>'
  '<div class="ab" style="left:60px;bottom:150px;width:120px;height:200px;background:#1b3237;clip-path:polygon(50% 0,100% 100%,0 100%)"></div>'
  '<div class="ab" style="left:250px;bottom:140px;width:110px;height:190px;background:#203a3f;clip-path:polygon(50% 0,100% 100%,0 100%)"></div>'
  '<div class="ab" style="left:0;right:0;bottom:0;height:200px;background:linear-gradient(0deg,#0d1a1d,rgba(13,26,29,0))"></div>',
  'BAJO LA<br>NIEBLA','#eaf3f1'),
'ciervos':("radial-gradient(circle at 50% 30%,#d9a441 0%,#8a5a1f 35%,#2b2a14 70%,#121208 100%)",
  ''.join('<div class="ab" style="left:%dpx;bottom:%dpx;width:%dpx;height:%dpx;background:#0e1309;clip-path:polygon(50%% 0,100%% 100%%,0 100%%)"></div>'%(x,b,w,h) for x,b,w,h in [(-20,90,110,300),(70,110,90,260),(300,95,120,320),(230,120,80,220),(150,130,70,180)])+
  '<div class="ab" style="left:155px;top:170px;width:90px;height:90px;border-radius:50%;background:#f3d98a;opacity:.9"></div>'
  '<div class="ab" style="left:0;right:0;bottom:0;height:230px;background:linear-gradient(0deg,#070a04,rgba(7,10,4,0))"></div>',
  'EL CLAN DE<br>LOS CIERVOS','#f6e7b6'),
'orbital':("radial-gradient(circle at 70% 25%,#3a2a7a 0%,#141033 45%,#05040d 100%)",
  stars(120,400,600)+'<div class="ab" style="left:-120px;top:300px;width:460px;height:460px;border-radius:50%;background:radial-gradient(circle at 70% 30%,#e07a4a,#7a2a3a 55%,#1a0a1a 80%);box-shadow:0 0 80px rgba(224,122,74,.4)"></div>'
  '<div class="ab" style="left:-180px;top:470px;width:760px;height:60px;border-radius:50%;border:3px solid rgba(255,210,170,.55);transform:rotate(-12deg)"></div>',
  'ORBITAL 9','#ffe3cf'),
'sombras':("linear-gradient(180deg,#f2b35b 0%,#e0703a 35%,#7a2f3a 60%,#1c1020 100%)",
  '<div class="ab" style="left:150px;top:150px;width:100px;height:100px;border-radius:50%;background:#ffe2a8"></div>'
  '<div class="ab" style="left:0;right:0;bottom:0;height:260px;background:#160c16"></div>'
  '<div class="ab" style="left:120px;bottom:0;width:160px;height:260px;background:#3a2530;clip-path:polygon(46% 0,54% 0,100% 100%,0 100%)"></div>'
  '<div class="ab" style="left:250px;bottom:255px;width:14px;height:120px;background:#160c16"></div><div class="ab" style="left:236px;bottom:360px;width:60px;height:6px;background:#160c16"></div>',
  'SOMBRAS<br>EN EL SUR','#ffe9cc'),
'bizarro':("linear-gradient(160deg,#ff3d7f 0%,#ffb627 50%,#2ec4b6 100%)",
  ''.join('<div class="ab" style="left:%dpx;top:%dpx;width:%dpx;height:%dpx;border-radius:50%%;background:%s;opacity:.85"></div>'%(x,y,s,s,c) for x,y,s,c in [(40,60,120,'#6a00f4'),(250,120,90,'#00b4d8'),(150,250,160,'#f72585'),(30,330,80,'#ffd60a'),(290,300,70,'#3a0ca3')])+
  '<div class="ab" style="left:0;right:0;bottom:0;height:220px;background:linear-gradient(0deg,#2b0a3d,rgba(43,10,61,0))"></div>',
  'MÉXICO<br>BIZARRO','#fff4d6'),
'plastico':("linear-gradient(180deg,#ffd1dc 0%,#f7a1c4 50%,#a26bd6 100%)",
  ''.join('<div class="ab" style="left:%dpx;top:%dpx;width:%dpx;height:%dpx;border-radius:24px;background:%s;transform:rotate(%ddeg);opacity:.9"></div>'%(x,y,w,h,c,r) for x,y,w,h,c,r in [(60,90,120,170,'#7bdff2',-12),(220,70,110,150,'#fef08a',10),(140,220,130,180,'#ffffff',4)])+
  '<div class="ab" style="left:0;right:0;bottom:0;height:200px;background:linear-gradient(0deg,#4a2470,rgba(74,36,112,0))"></div>',
  'RECUERDOS<br>DE PLÁSTICO','#fff'),
'marea':("linear-gradient(180deg,#0b2545 0%,#13315c 40%,#1d5c8a 70%,#8ecae6 100%)",
  ''.join('<div class="ab" style="left:-60px;right:-60px;top:%dpx;height:120px;border-radius:50%%;border-top:6px solid rgba(142,202,230,%.2f)"></div>'%(y,o) for y,o in [(250,.5),(300,.7),(350,.9),(400,.6)])+
  '<div class="ab" style="left:250px;top:110px;width:70px;height:70px;border-radius:50%;background:#f1faee;box-shadow:0 0 40px #f1faee"></div>'
  '<div class="ab" style="left:0;right:0;bottom:0;height:200px;background:linear-gradient(0deg,#06142a,rgba(6,20,42,0))"></div>',
  'MAREA<br>ALTA','#e8f4fa'),
'herencia':("radial-gradient(circle at 50% 35%,#7a2e2e 0%,#3d1418 50%,#140608 100%)",
  '<div class="ab" style="left:70px;top:80px;width:260px;height:330px;border:6px double #d4af37;border-radius:6px;box-shadow:0 0 30px rgba(212,175,55,.25)"></div>'
  '<div class="ab" style="left:170px;top:150px;width:60px;height:60px;border-radius:50%;background:radial-gradient(circle,#ffe8a3,#d4af37 45%,rgba(212,175,55,0) 70%)"></div>'
  '<div class="ab" style="left:165px;top:215px;width:70px;height:70px;border-radius:50%;border:12px solid #d4af37"></div><div class="ab" style="left:192px;top:280px;width:16px;height:100px;background:#d4af37"></div><div class="ab" style="left:208px;top:340px;width:26px;height:12px;background:#d4af37"></div><div class="ab" style="left:208px;top:362px;width:18px;height:12px;background:#d4af37"></div>'
  '<div class="ab" style="left:0;right:0;bottom:0;height:220px;background:linear-gradient(0deg,#0d0405,rgba(13,4,5,0))"></div>',
  'LA HERENCIA<br>DE LOS VÉLEZ','#f3dc8f'),
'sotano':("linear-gradient(180deg,#0c0c0f 0%,#17141a 60%,#050505 100%)",
  '<div class="ab" style="left:110px;top:70px;width:180px;height:300px;border:10px solid #2a2228;border-bottom:none"></div>'
  '<div class="ab" style="left:120px;top:250px;width:160px;height:120px;background:linear-gradient(0deg,#ff1e1e,#7a0000);box-shadow:0 0 60px #ff1e1e"></div>'
  + ''.join('<div class="ab" style="left:120px;top:%dpx;width:160px;height:6px;background:rgba(0,0,0,.55)"></div>'%y for y in (270,295,320,345)) +
  '<div class="ab" style="left:0;right:0;bottom:0;height:200px;background:linear-gradient(0deg,#050505,rgba(5,5,5,0))"></div>',
  'EL SÓTANO DE<br>LA CALLE 4','#ff4d4d'),
'mayo':("linear-gradient(180deg,#264653 0%,#2a9d8f 40%,#e9c46a 75%,#f4a261 100%)",
  '<div class="ab" style="left:-50px;right:-50px;bottom:180px;height:160px;background:#1d3a40;border-radius:50% 50% 0 0"></div>'
  '<div class="ab" style="left:0;right:0;bottom:0;height:200px;background:linear-gradient(0deg,#10232a,#1d3a40)"></div>'
  '<div class="ab" style="left:180px;bottom:330px;width:40px;height:40px;border-radius:50%;background:#fff3c4"></div>',
  'LOS DÍAS<br>DE MAYO','#fff3c4'),
}
def html(k,w,h,backdrop=False):
    bg,deco,tit,col=P[k]
    fs=58 if not backdrop else 0
    titulo='' if backdrop else '<div class="t" style="bottom:70px;font:700 %dpx/1.05 \'DejaVu Serif\',serif;color:%s">%s</div><div class="s" style="bottom:36px">UNA SERIE ORIGINAL</div>'%(40 if len(tit)>20 else 46 if len(tit)>14 else 54,col,tit)
    return '<html><head><style>'+(CSS%(w,h))+'</style></head><body style="background:'+bg+'"><div style="position:absolute;left:0;top:0;width:400px;height:600px;'+('zoom:2.5' if backdrop else '')+'">'+deco+'</div>'+titulo+'</body></html>'
with sync_playwright() as p:
    b=p.chromium.launch(executable_path='/usr/bin/google-chrome',args=['--disable-gpu'])
    pg=b.new_page(viewport={'width':400,'height':600})
    for k in P:
        pg.set_viewport_size({'width':400,'height':600});pg.set_content(html(k,400,600));pg.screenshot(path='art/%s.png'%k)
        pg.set_viewport_size({'width':1000,'height':1500});pg.set_content(html(k,1000,1500,True));pg.screenshot(path='art/%s_b.png'%k,clip={'x':0,'y':{'orbital':520,'marea':300,'mayo':420,'sotano':380,'herencia':240}.get(k,180),'width':1000,'height':560})
    b.close()
print('ok')

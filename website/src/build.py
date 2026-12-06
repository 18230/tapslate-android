# Merged Tapslate site: strings.py (+ translations in tr/<code>.json, reused keys from the three
# former sites' all.json) -> all.json ; template parts -> public/index.html
import json,html,re,os,sys
sys.path.insert(0,os.path.dirname(os.path.abspath(__file__)))
from strings import S
order=["en","zh-Hans","zh-Hant","ja","ko","de","fr","es","pt","it","ru","ar","hi","id","th","tr","vi"]
if os.path.exists('src_all'):
    src={k:json.load(open(f'src_all/{k}.json')) for k in 'amw'}
    tr={c:json.load(open(f'tr/{c}.json')) for c in order if c!='en'}
    d={}
    for c in order:
        d[c]={}
        for k,v in S.items():
            d[c][k]= (v if c=='en' else tr[c][k]) if isinstance(v,str) else src[v[0]][c][v[1]]
    json.dump(d,open('all.json','w'),ensure_ascii=False,indent=1)
d=json.load(open('all.json')); en=d['en']
DL={"android":"https://github.com/18230/tapslate-android/releases/latest/download/Tapslate.apk","mac":"https://github.com/18230/tapslate-mac/releases/latest","win":"https://github.com/18230/tapslate-windows/releases/latest"}
SITE="https://tapslate.geekicool.com"
I={
"android":'<svg viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path fill-rule="evenodd" d="M3.5 18.5a8.5 8.5 0 0 1 17 0zM8.6 13.4a1.1 1.1 0 1 0 0 2.2 1.1 1.1 0 0 0 0-2.2zm6.8 0a1.1 1.1 0 1 0 0 2.2 1.1 1.1 0 0 0 0-2.2z"/><path d="M6.6 7.2l1.9 3M17.4 7.2l-1.9 3" stroke="currentColor" stroke-width="1.6" stroke-linecap="round"/></svg>',
"mac":'<svg viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path d="M12.152 6.896c-.948 0-2.415-1.078-3.96-1.04-2.04.027-3.91 1.183-4.961 3.014-2.117 3.675-.546 9.103 1.519 12.09 1.013 1.454 2.208 3.09 3.792 3.039 1.52-.065 2.09-.987 3.935-.987 1.831 0 2.35.987 3.96.948 1.637-.026 2.676-1.48 3.676-2.948 1.156-1.688 1.636-3.325 1.662-3.415-.039-.013-3.182-1.221-3.22-4.857-.026-3.04 2.48-4.494 2.597-4.559-1.429-2.09-3.623-2.324-4.39-2.376-2-.156-3.675 1.09-4.61 1.09zM15.53 3.83c.843-1.012 1.4-2.427 1.245-3.83-1.207.052-2.662.805-3.532 1.818-.78.896-1.454 2.338-1.273 3.714 1.338.104 2.715-.688 3.559-1.701"/></svg>',
"win":'<svg viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path d="M3 5.2l7.4-1v7.2H3zM11.4 4l9.6-1.4v8.8h-9.6zM3 12.6h7.4v7.2l-7.4-1zM11.4 12.6H21v8.8l-9.6-1.4z"/></svg>'}
GH='<svg viewBox="0 0 16 16" fill="currentColor" aria-hidden="true"><path d="M8 0C3.58 0 0 3.58 0 8c0 3.54 2.29 6.53 5.47 7.59.4.07.55-.17.55-.38 0-.19-.01-.82-.01-1.49-2.01.37-2.53-.49-2.69-.94-.09-.23-.48-.94-.82-1.13-.28-.15-.68-.52-.01-.53.63-.01 1.08.58 1.23.82.72 1.21 1.87.87 2.33.66.07-.52.28-.87.51-1.07-1.78-.2-3.64-.89-3.64-3.95 0-.87.31-1.59.82-2.15-.08-.2-.36-1.02.08-2.12 0 0 .67-.21 2.2.82.64-.18 1.32-.27 2-.27.68 0 1.36.09 2 .27 1.53-1.04 2.2-.82 2.2-.82.44 1.1.16 1.92.08 2.12.51.56.82 1.27.82 2.15 0 3.07-1.87 3.75-3.65 3.95.29.25.54.73.54 1.48 0 1.07-.01 1.93-.01 2.2 0 .21.15.46.55.38A8.013 8.013 0 0016 8c0-4.42-3.58-8-8-8z"/></svg>'
GLOBE='<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7"><circle cx="12" cy="12" r="9"/><path d="M3 12h18M12 3c2.5 2.6 3.8 5.6 3.8 9s-1.3 6.4-3.8 9c-2.5-2.6-3.8-5.6-3.8-9S9.5 5.6 12 3z"/></svg>'
TR='<svg viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path d="M12.87 15.07l-2.54-2.51.03-.03c1.74-1.94 2.98-4.17 3.71-6.53H17V4h-7V2H8v2H1v1.99h11.17C11.5 7.92 10.44 9.75 9 11.35 8.07 10.32 7.3 9.19 6.69 8h-2c.73 1.63 1.73 3.17 2.98 4.56l-5.09 5.02L4 19l5-5 3.11 3.11.76-2.04zM18.5 10h-2L12 22h2l1.12-3h4.75L21 22h2l-4.5-12zm-2.62 7l1.62-4.33L19.12 17h-3.24z"/></svg>'
ARR='<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"><path d="M9 7l-5 5 5 5M15 7l5 5-5 5"/></svg>'
DLI='<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M12 4v11m0 0l-4.5-4.5M12 15l4.5-4.5M5 20h14"/></svg>'
NAME={"android":"Android","mac":"Mac","win":"Windows"}; ID={"android":"android","mac":"mac","win":"windows"}
SYS={"android":"Android 8.0+","mac":"macOS 12+","win":"Windows 10/11"}
cards=""
for p in ["android","mac","win"]:
    cards+=f'''   <article class="pk rv" id="{ID[p]}" data-p="{p}"><span class="yr" data-i18n="plat.yours"></span>
    <div class="ph"><div class="ic">{I[p]}</div><div><h3>{NAME[p]}</h3><small>{SYS[p]}</small></div></div>
    <dl><dt data-i18n="plat.trigger"></dt><dd data-i18n="{p}.trigger"></dd><dt data-i18n="plat.lives"></dt><dd data-i18n="{p}.lives"></dd><dt data-i18n="plat.ocr"></dt><dd data-i18n="{p}.ocr"></dd></dl>
    <a class="btn btn-p" href="{DL[p]}" rel="noopener">{DLI}<span data-i18n="dl.{p}"></span></a>
    <small class="note" data-i18n="req.{p}"></small>
   </article>
'''
steps=""
for p,px in [("android","a"),("mac","m"),("win","w")]:
    steps+=f'   <div class="steps" data-for="{p}"{"" if p=="android" else " hidden"}>'+"".join(f'<div class="st"><h3 data-i18n="{px}.how{i}.title"></h3><p data-i18n="{px}.how{i}.body"></p></div>' for i in (1,2,3))+'</div>\n'
def q(qk,ak,op=False): return f'    <details{" open" if op else ""}><summary data-i18n="{qk}"></summary><p data-i18n="{ak}"></p></details>\n'
faq=('   <div class="fgp"><h3 data-i18n="faq.general"></h3>\n'+q("q.free","a.free",True)+q("q.priv","a.priv")+q("q.langs","a.langs")+'   </div>\n'
 +f'   <div class="fgp"><h3>{I["android"]}Android</h3>\n'+q("q.need","a.need.android")+q("q.perm","a.perm.android")+'   </div>\n'
 +f'   <div class="fgp"><h3>{I["mac"]}Mac</h3>\n'+q("q.need","a.need.mac")+q("q.perm","a.perm.mac")+'   </div>\n'
 +f'   <div class="fgp"><h3>{I["win"]}Windows</h3>\n'+q("q.need","a.need.win")+q("q.smart","a.smart")+'   </div>\n')
head=open('head.html').read(); body=open('body.html').read()
css=open('base.css').read()+open('extra.css').read()
js=open('script.js').read()
s=head.replace('/*CSS*/',css)+body+'\n<script id="i18n" type="application/json">/*I18N*/</script>\n<script>\n'+js+'</script>\n</body>\n</html>\n'
hl="\n".join(f'<link rel="alternate" hreflang="{c}" href="{SITE}/{"" if c=="en" else c+"/"}">' for c in order)+f'\n<link rel="alternate" hreflang="x-default" href="{SITE}/">'
langs=["简体中文","繁體中文","English","日本語","한국어","Français","Deutsch","Español","Português (Brasil)","Português (Portugal)","Italiano","Русский","العربية","हिन्दी","বাংলা","اردو","فارسی","Türkçe","ไทย","Tiếng Việt","Bahasa Indonesia","Bahasa Melayu","Filipino","Nederlands","Polski","Українська","Čeština","Română","Magyar","Ελληνικά","Svenska","Dansk","Norsk","Suomi","עברית"]
R={"<!--HREFLANG-->":hl,"<!--CHIPS-->":"".join(f'<span>{html.escape(x)}</span>' for x in langs),"@@CARDS@@":cards,"@@STEPS@@":steps,"@@FAQ@@":faq,
   "@@GH@@":GH,"@@GLOBE@@":GLOBE,"@@TR@@":TR,"@@ARR@@":ARR,"@@DLI@@":DLI}
for p in I: R[f"@@I_{p}@@"]=I[p]; R[f"@@DL_{p}@@"]=DL[p]
for k,v in R.items(): s=s.replace(k,v)
s=s.replace("/*I18N*/",json.dumps(d,ensure_ascii=False).replace("</","<\\/"))
s=re.sub(r'(<(p|h2|h3|summary|small|span|a|button|dd|dt)\b[^>]*\bdata-i18n="([^"]+)"[^>]*>)[^<]*(</\2>)',lambda m:m.group(1)+html.escape(en[m.group(3)],quote=False)+m.group(4),s)
s=re.sub(r'(<title data-i18n-head="meta.title">)[^<]*(</title>)',lambda m:m.group(1)+html.escape(en['meta.title'])+m.group(2),s)
s=re.sub(r'content="" data-i18n-head="([^"]+)"',lambda m:f'content="{html.escape(en[m.group(1)])}" data-i18n-head="{m.group(1)}"',s)
miss=set(re.findall(r'data-i18n(?:-aria)?="([^"]+)"',s))-set(en); assert not miss,miss
assert '@@' not in s,"leftover"
os.makedirs('public',exist_ok=True); open('public/index.html','w').write(s); print(len(s))

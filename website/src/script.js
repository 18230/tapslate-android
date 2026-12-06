(function(){
var DL={android:"@@DL_android@@",mac:"@@DL_mac@@",win:"@@DL_win@@"};
var SITE="https://tapslate.geekicool.com";
var D=JSON.parse(document.getElementById('i18n').textContent);
var NAMES={"en":"English","zh-Hans":"简体中文","zh-Hant":"繁體中文","ja":"日本語","ko":"한국어","de":"Deutsch","fr":"Français","es":"Español","pt":"Português","it":"Italiano","ru":"Русский","ar":"العربية","hi":"हिन्दी","id":"Bahasa Indonesia","th":"ไทย","tr":"Türkçe","vi":"Tiếng Việt"};
var CODES=Object.keys(NAMES),RTL={ar:1};
function pick(){var seg=location.pathname.split('/')[1]||'';for(var i=0;i<CODES.length;i++)if(CODES[i].toLowerCase()===seg.toLowerCase())return CODES[i];return null}
var cur=pick()||'en';
// visitor platform
var ua=navigator.userAgent||'',OS=null;
if(/Android/i.test(ua))OS='android';
else if(/iPhone|iPad|iPod/.test(ua)||(/Macintosh/.test(ua)&&navigator.maxTouchPoints>1))OS=null;
else if(/Mac OS X|Macintosh/.test(ua))OS='mac';
else if(/Windows/.test(ua))OS='win';
var HASH={android:'android',mac:'mac',windows:'win'};
function t(k){return (D[cur]&&D[cur][k])||D.en[k]||''}
function url(c){return SITE+(c==='en'?'/':'/'+c+'/')}
function setMeta(sel,attr,val){var e=document.querySelector(sel);if(e)e.setAttribute(attr,val)}
function apply(){
 var h=document.documentElement;h.lang=cur;h.dir=RTL[cur]?'rtl':'ltr';
 document.querySelectorAll('[data-i18n]').forEach(function(e){var v=t(e.getAttribute('data-i18n'));if(v)e.textContent=v});
 document.querySelectorAll('[data-i18n-aria]').forEach(function(e){e.setAttribute('aria-label',t(e.getAttribute('data-i18n-aria')))});
 document.title=t('meta.title');
 document.querySelectorAll('[data-i18n-head]').forEach(function(e){if(e.tagName!=='TITLE')e.setAttribute('content',t(e.getAttribute('data-i18n-head')))});
 setMeta('link[rel=canonical]','href',url(cur));setMeta('meta[property="og:url"]','content',url(cur));setMeta('meta[property="og:locale"]','content',cur.replace('-','_'));
 document.getElementById('ld-app').textContent=JSON.stringify({"@context":"https://schema.org","@type":"SoftwareApplication","name":"Tapslate","operatingSystem":"Android 8.0+, macOS 12+, Windows 10/11","applicationCategory":"UtilitiesApplication","description":t('meta.desc'),"inLanguage":cur,"url":url(cur),"image":SITE+"/assets/og.png","downloadUrl":[DL.android,DL.mac,DL.win],"offers":{"@type":"Offer","price":"0","priceCurrency":"USD"}});
 var qa=[];document.querySelectorAll('#faq details').forEach(function(d){qa.push({"@type":"Question","name":d.querySelector('summary').textContent,"acceptedAnswer":{"@type":"Answer","text":d.querySelector('p').textContent}})});
 document.getElementById('ld-faq').textContent=JSON.stringify({"@context":"https://schema.org","@type":"FAQPage","inLanguage":cur,"mainEntity":qa});
 document.querySelectorAll('.ls-sel').forEach(function(s){s.value=cur});
 platform();demo(curDemo);
}
// platform-aware bits
function platform(){
 var lbl=OS?t('dl.'+OS):t('nav.download');
 document.querySelectorAll('.dl-auto').forEach(function(a){a.href=OS?DL[OS]:'#download';if(OS)a.rel='noopener'});
 document.querySelectorAll('.ctas .dl-lbl').forEach(function(s){s.textContent=OS?t('dl.'+OS):t('dl.any')});
 document.querySelectorAll('.mm .dl-lbl').forEach(function(s){s.textContent=lbl});
}
if(OS){
 var pks=document.querySelector('.pks'),me=pks.querySelector('[data-p="'+OS+'"]');me.classList.add('me');pks.insertBefore(me,pks.firstChild);
 var cbs=document.querySelector('.cbs'),cb=cbs.querySelector('[data-p="'+OS+'"]');cb.classList.add('me');cbs.insertBefore(cb,cbs.firstChild);
}else{document.querySelector('.cbs .btn').classList.add('me')}
document.querySelector('.hero .win').classList.add(OS==='win'?'os-win':'os-mac');
// language select
document.querySelectorAll('.ls-sel').forEach(function(s){
 CODES.forEach(function(c){var o=document.createElement('option');o.value=c;o.textContent=NAMES[c];o.lang=c;s.appendChild(o)});
 s.addEventListener('change',function(){cur=s.value;history.pushState(null,'',(cur==='en'?'/':'/'+cur+'/')+location.hash);apply();closeMenu()});
});
window.addEventListener('popstate',function(){cur=pick()||'en';apply()});
document.getElementById('yr').textContent=new Date().getFullYear();
// menu
var hdr=document.getElementById('hdr'),mb=hdr.querySelector('.mb');
function closeMenu(){hdr.classList.remove('open');mb.setAttribute('aria-expanded','false');document.body.style.overflow=''}
mb.addEventListener('click',function(){var o=hdr.classList.toggle('open');mb.setAttribute('aria-expanded',o);document.body.style.overflow=o?'hidden':''});
hdr.querySelectorAll('.mm a').forEach(function(a){a.addEventListener('click',closeMenu)});
addEventListener('scroll',function(){hdr.classList.toggle('sc',scrollY>8)},{passive:true});
// how-it-works platform tabs
var mock=document.getElementById('mock');
function how(p){
 document.querySelectorAll('.ptabs button').forEach(function(b){var on=b.getAttribute('data-p')===p;b.classList.toggle('on',on);b.setAttribute('aria-selected',on)});
 document.querySelectorAll('.hw .steps').forEach(function(s){s.hidden=s.getAttribute('data-for')!==p});
 var w=mock.querySelector('.win');mock.querySelector('.phone').hidden=p!=='android';w.hidden=p==='android';
 w.classList.toggle('os-win',p==='win');w.classList.toggle('os-mac',p==='mac');
}
document.querySelectorAll('.ptabs button').forEach(function(b){b.addEventListener('click',function(){how(b.getAttribute('data-p'))})});
how(OS||'android');
// anchors #android #mac #windows
function hashGo(){var p=HASH[location.hash.slice(1)];if(!p)return;how(p);var el=document.getElementById(location.hash.slice(1));if(el){el.classList.add('in');setTimeout(function(){el.scrollIntoView({block:'center'})},60)}}
addEventListener('hashchange',hashGo);
// hero demo
var SETS=["zh-Hans_en_wiki","zh-Hans_ja_news","zh-Hans_ko_naver"],curDemo=0;
var scene=document.getElementById('scene');
function demo(i){curDemo=i;
 scene.querySelectorAll('img.bf').forEach(function(e){e.src='/assets/in_'+SETS[i]+'.jpg';e.alt=t('demo.before')+' — '+t('demo.tab'+(i+1))});
 scene.querySelectorAll('img.af').forEach(function(e){e.src='/assets/out_'+SETS[i]+'.jpg';e.alt=t('demo.after')+' — '+t('demo.tab'+(i+1))});
 document.querySelectorAll('.tabs button').forEach(function(b){var on=+b.getAttribute('data-i')===i;b.classList.toggle('on',on);b.setAttribute('aria-selected',on)})}
document.querySelectorAll('.tabs button').forEach(function(b){b.addEventListener('click',function(){demo(+b.getAttribute('data-i'))})});
SETS.forEach(function(s){new Image().src='/assets/out_'+s+'.jpg'});
var dscr=scene.querySelector('.win .scr'),drag=false,auto=true;
function setP(x){var r=dscr.getBoundingClientRect(),p=Math.max(0,Math.min(1,(x-r.left)/r.width));scene.style.setProperty('--p',(p*100).toFixed(1)+'%')}
scene.addEventListener('pointerdown',function(e){drag=true;auto=false;scene.setPointerCapture(e.pointerId);setP(e.clientX)});
scene.addEventListener('pointermove',function(e){if(drag)setP(e.clientX)});
scene.addEventListener('pointerup',function(){drag=false});scene.addEventListener('pointercancel',function(){drag=false});
if(!matchMedia('(prefers-reduced-motion: reduce)').matches){var t0=null;requestAnimationFrame(function an(ts){if(!auto)return;t0=t0||ts;var k=(ts-t0)/1000;if(k>2.6){scene.style.setProperty('--p','50%');return}var p=50+40*Math.sin(k*Math.PI/1.3)*Math.max(0,1-k/2.6);scene.style.setProperty('--p',p+'%');requestAnimationFrame(an)})}
// reveal
var io=new IntersectionObserver(function(es){es.forEach(function(e){if(e.isIntersecting){e.target.classList.add('in');io.unobserve(e.target)}})},{rootMargin:'0px 0px -8% 0px'});
document.querySelectorAll('.rv').forEach(function(e){io.observe(e)});
apply();hashGo();
})();

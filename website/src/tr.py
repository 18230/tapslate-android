import json,sys,urllib.request,concurrent.futures as cf,os
p={}
for l in open(os.path.expanduser('~/.screentranslator/llm.properties')):
    if '=' in l: k,v=l.strip().split('=',1); p[k]=v
D='/tmp/msite'
en=json.load(open(D+'/new_en.json'))
L={"zh-Hans":"Simplified Chinese","zh-Hant":"Traditional Chinese (Taiwan)","ja":"Japanese","ko":"Korean","de":"German","fr":"French","es":"Spanish","pt":"Brazilian Portuguese","it":"Italian","ru":"Russian","ar":"Modern Standard Arabic","hi":"Hindi","id":"Indonesian","th":"Thai","tr":"Turkish","vi":"Vietnamese"}
def go(code):
    if os.path.exists(f'{D}/{code}.json'): return code,'skip'
    prompt=("Translate the JSON values of this marketing website for a screen-translation app (Android, Mac and Windows) into %s. "
     "Write natural, polished, concise native marketing copy as a top tech company would (not literal). "
     "Keep these exactly as written: 'Tapslate', 'Android', 'Mac', 'Windows', 'PaddleOCR', 'Apple Vision', 'OpenAI', 'GitHub', '⌥Q', 'Alt+Q', numbers, and symbols like ·, × and →. "
     "Short labels (keys plat.trigger, plat.lives, plat.ocr, plat.yours, faq.general, nav.platforms) must stay short UI labels. "
     "Keep meta.title under 70 characters and meta.desc under 160 characters. Return ONLY the JSON object with identical keys.\n\n")%L[code]+json.dumps(en,ensure_ascii=False,indent=1)
    body={"model":p['model'],"messages":[{"role":"user","content":prompt}],"temperature":0.3,"response_format":{"type":"json_object"}}
    err=''
    for a in range(3):
        try:
            r=urllib.request.Request(p['baseUrl'].rstrip('/')+'/chat/completions',json.dumps(body).encode(),{"Content-Type":"application/json","Authorization":"Bearer "+p["apiKey"],"User-Agent":"curl/8.4.0"})
            t=json.load(urllib.request.urlopen(r,timeout=240))['choices'][0]['message']['content']
            t=t[t.find('{'):t.rfind('}')+1]; d=json.loads(t)
            miss=set(en)-set(d)
            if miss: raise Exception('missing %s'%miss)
            for k in ('mac.trigger','win.trigger'):
                tok='⌥Q' if k[0]=='m' else 'Alt+Q'
                if tok not in d[k]: raise Exception('token lost '+k)
            json.dump({k:d[k] for k in en},open(f'{D}/{code}.json','w'),ensure_ascii=False,indent=1); return code,'ok'
        except Exception as e:
            err=str(e)[:200]
    return code,'FAIL '+err
with cf.ThreadPoolExecutor(8) as ex:
    for r in ex.map(go,L): print(r,flush=True)

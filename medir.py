import json,subprocess,time,urllib.request as U,os,gzip,sqlite3
def get(u):
    return U.urlopen(U.Request(u,headers={'User-Agent':'m'}),timeout=600)
def api(u): return json.load(get(u))
print("# tendencias")
try:
    for m in api("https://huggingface.co/api/models?filter=gguf&sort=trendingScore&limit=100&expand[]=gguf&expand[]=downloads&expand[]=lastModified"):
        t=(m.get('gguf') or {}).get('total',0)
        if 0<t<2.6e9: print(m['id'],round(t/1e9,2),m.get('downloads'),m.get('lastModified','')[:10],(m.get('gguf') or {}).get('architecture'))
except Exception as e: print(e)
C=[("unsloth/Qwen3.5-0.8B-GGUF","Q4_0"),("unsloth/Qwen3.5-2B-GGUF","Q4_0"),("unsloth/Llama-3.2-1B-Instruct-GGUF","Q4_0"),("unsloth/gemma-3-1b-it-qat-GGUF","Q4_0"),("openbmb/MiniCPM5-1B-GGUF","Q4"),("LiquidAI/LFM2.5-1.2B-Instruct-GGUF","Q4_0"),("ibm-granite/granite-4.0-1b-GGUF","Q4_0")]
SYS=lambda t:f"""You are Alex, a friendly native English speaker chatting with a person who is learning English. The topic is: {t}.
Stay on the topic. Use simple, natural, everyday English. Reply with one to three short sentences and usually end with one question.
Never use lists, headings, emojis or special formatting. Always write in English, even if the person writes in Spanish."""
CH=[("Job interview for a civil engineer",["Hello, good morning. I am here for the interview.","I am study civil engineering in the university and I want work in construction.","Yesterday I go to a building site and I see how they pour the concrete.","What means deadline?","My weak point is that I am very perfectionist."]),
("Viajes y comida",["Hi! I like travel with my family.","We was in Cusco last year, it is very beautiful.","No entiendo, puedes repetir más fácil?","I eated ceviche and it was delicious."])]
TR=[("deadline","We have a tight deadline, so the team is working late."),("looking forward to","I'm looking forward to hearing about your trip."),("pour","They pour the concrete early in the morning."),("get along with","Do you get along with your coworkers?"),("How long have you been studying engineering?","")]
def chat(ms,n=160,temp=0.7):
    b=json.dumps(dict(messages=ms,max_tokens=n,temperature=temp,top_p=0.9,top_k=20,seed=7,chat_template_kwargs=dict(enable_thinking=False))).encode()
    r=json.load(U.urlopen(U.Request("http://127.0.0.1:8099/v1/chat/completions",b,{'Content-Type':'application/json'}),timeout=300))
    return r['choices'][0]['message']['content'],r['timings']
for repo,q in C:
    print(f"\n# {repo}",flush=True)
    try:
        info=api(f"https://huggingface.co/api/models/{repo}?blobs=true")
        fs=[s for s in info['siblings'] if s['rfilename'].endswith('.gguf') and 'mmproj' not in s['rfilename']]
        print([ (s['rfilename'],round(s.get('size',0)/1e6)) for s in fs if 'Q4' in s['rfilename'].upper()], (info.get('cardData') or {}).get('license'), info['sha'])
        f=[s for s in fs if q in s['rfilename'].upper()][0]
        print('uso',f['rfilename'],(f.get('lfs') or {}).get('sha256'))
        subprocess.run(['curl','-sLf','-o','/tmp/m.gguf',f"https://huggingface.co/{repo}/resolve/main/{f['rfilename']}"],check=True)
        for t in (2,4):
            r=subprocess.run(['/tmp/b/bin/llama-bench','-m','/tmp/m.gguf','-p','256','-n','48','-t',str(t),'-r','2','-o','json'],capture_output=True,text=True)
            print('hilos',t,[(x['n_prompt'],x['n_gen'],round(x['avg_ts'],1)) for x in json.loads(r.stdout)])
        p=subprocess.Popen(['/tmp/b/bin/llama-server','-m','/tmp/m.gguf','-c','4096','-np','1','-t','4','--port','8099','--jinja'],stdout=subprocess.DEVNULL,stderr=open('/tmp/s.log','w'))
        for _ in range(120):
            try: get("http://127.0.0.1:8099/health"); break
            except Exception: time.sleep(1)
        try:
            print('RSS MB',[l for l in open(f'/proc/{p.pid}/status') if 'VmRSS' in l or 'RssAnon' in l])
            for t,us in CH:
                ms=[dict(role='system',content=SYS(t))]
                ms.append(dict(role='user',content='(Start the conversation: greet me and ask a first question about the topic.)'))
                a,_=chat(ms); ms.append(dict(role='assistant',content=a)); print(f'## {t}\nIA:',a)
                for u in us:
                    ms.append(dict(role='user',content=u)); a,tm=chat(ms); ms.append(dict(role='assistant',content=a))
                    print('YO:',u,'\nIA:',a,f"[{tm['predicted_n']} tok]")
            print('## significado')
            for w,c in TR:
                x=f'Sentence: "{c}"\n' if c else ''
                a,_=chat([dict(role='user',content=f'{x}Traduce al español «{w}»'+(' según su sentido en esa oración' if c else '')+'. Responde solo con la traducción, sin explicaciones.')],60,0.1); print(w,'→',a)
                if c:
                    a,_=chat([dict(role='user',content=f'{x}Explica en español, en una frase corta y sencilla, qué significa «{w}» en esa oración.')],90,0.1); print('   ',a)
        finally: p.kill(); p.wait()
    except Exception as e: print('ERROR',repr(e))
print("\n# wikdict")
os.makedirs('datos',exist_ok=True)
for u in ["https://download.wikdict.com/dictionaries/sqlite/2/en-es.sqlite3","https://download.wikdict.com/dictionaries/sqlite/2_2025-11/en-es.sqlite3"]:
    try:
        d=get(u).read(); open('datos/en-es.sqlite3','wb').write(d); print(u,len(d))
        c=sqlite3.connect('datos/en-es.sqlite3')
        for n,s in c.execute("select name,sql from sqlite_master"): print(n,s,c.execute(f'select count(*) from "{n}"').fetchone() if s and 'TABLE' in s.upper() else '')
        break
    except Exception as e: print(u,repr(e))

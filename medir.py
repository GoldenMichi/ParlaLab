import json,subprocess,time,urllib.request as U,os,gzip,sqlite3
def get(u):
    return U.urlopen(U.Request(u,headers={'User-Agent':'m'}),timeout=600)
def api(u): return json.load(get(u))
import re
for au in ("Qwen","google","LiquidAI","meta-llama","HuggingFaceTB"):
    try: print(au,[(x['id'].split('/')[1],x['createdAt'][:10]) for x in api(f"https://huggingface.co/api/models?author={au}&sort=createdAt&direction=-1&limit=100") if re.search(r'(^|[-_])(0\.\d+|1|1\.\d+|2|E2|350|700|3)[BbMm]',x['id'])][:14])
    except Exception as e: print(au,e)
C=[("unsloth/Qwen3.5-0.8B-GGUF","Q4_0"),("unsloth/Qwen3.5-0.8B-GGUF","Q8_0"),("unsloth/Qwen3.5-2B-GGUF","Q4_0"),("unsloth/Qwen3.5-2B-GGUF","Q4_K_M")]
SYS=lambda t:f"""You are Alex, a friendly person having a relaxed chat in English with a learner of English. You are talking about: {t}.
Rules:
- Write one or two short sentences in simple, everyday English, then ask one easy question about the topic.
- React to what the learner just said. Never repeat a question you already asked.
- If the learner asks what a word means, explain it with easy words and an example.
- If the learner writes in Spanish or does not understand, say your last message again with easier English words.
- Always write in English. No lists, no emojis, no special formatting."""
CH=[("Job interview for a civil engineer",["Hello, good morning. I am here for the interview.","I am study civil engineering in the university and I want work in construction.","Yesterday I go to a building site and I see how they pour the concrete.","What means deadline?","My weak point is that I am very perfectionist."]),
("Viajes y comida",["Hi! I like travel with my family.","We was in Cusco last year, it is very beautiful.","No entiendo, puedes repetir más fácil?","I eated ceviche and it was delicious.","I don't understand.","ok bye, see you tomorrow"])]
TR=[("deadline","We have a tight deadline, so the team is working late."),("looking forward to","I'm looking forward to hearing about your trip."),("pour","They pour the concrete early in the morning."),("get along with","Do you get along with your coworkers?"),("How long have you been studying engineering?","")]
def chat(ms,n=160,temp=0.7):
    b=json.dumps(dict(messages=ms,max_tokens=n,temperature=temp,top_p=0.8,top_k=20,seed=7,presence_penalty=1.0,chat_template_kwargs=dict(enable_thinking=False))).encode()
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
                ms.append(dict(role='user',content='Hi Alex!'))
                a,_=chat(ms); ms.append(dict(role='assistant',content=a)); print(f'## {t}\nIA:',a)
                for u in us:
                    ms.append(dict(role='user',content=u)); a,tm=chat(ms); ms.append(dict(role='assistant',content=a))
                    print('YO:',u,'\nIA:',a,f"[{tm['predicted_n']} tok]")
        finally: p.kill(); p.wait()
    except Exception as e: print('ERROR',repr(e))

print("\n# traductor")
i=api("https://huggingface.co/api/models/Xenova/opus-mt-en-es?blobs=true"); print(i['sha'],[(s['rfilename'],s.get('size'),(s.get('lfs') or {}).get('sha256')) for s in i['siblings'] if 'quant' in s['rfilename'] or not s['rfilename'].endswith('onnx')])
print(api("https://huggingface.co/api/models/Helsinki-NLP/opus-mt-en-es").get('cardData'))

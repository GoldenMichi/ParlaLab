import sqlite3,urllib.request as U
open('/tmp/d','wb').write(U.urlopen(U.Request("https://download.wikdict.com/dictionaries/sqlite/2/en-es.sqlite3",headers={'User-Agent':'m'})).read())
c=sqlite3.connect('/tmp/d')
print([r[0] for r in c.execute("select sql from sqlite_master where sql like '%INDEX%'")], c.execute("pragma user_version").fetchall())
for w in ("deadline","pour","get along","look forward to","looking forward to","tight","went","go","worker","Monday","ceviche","give up","interview"):
    print('\n##',w)
    for r in c.execute("select lexentry,sense_num,substr(sense,1,70),trans_list,score,is_good,importance from translation where written_rep=? limit 9",(w,)): print(r)
    print('S',c.execute("select * from simple_translation where written_rep=?",(w,)).fetchall())
import json
v=json.load(U.urlopen("https://huggingface.co/Xenova/opus-mt-en-es/resolve/main/vocab.json"))
print(len(v),{k:v[k] for k in ("</s>","<unk>","<pad>")},list(v.items())[:8])
print(U.urlopen("https://huggingface.co/Xenova/opus-mt-en-es/raw/main/config.json").read().decode()[:1500])
import hashlib
for f in ("source.spm","vocab.json"): print(f,hashlib.sha256(U.urlopen("https://huggingface.co/Xenova/opus-mt-en-es/resolve/4b002a4c7edd54a7ced58877258b87f7efd3f892/"+f).read()).hexdigest())

"""Mide cuánto acierta el corrector de la app: medir.py CARPETA_DEL_MODELO"""
import re, sys, time
rows = []
def load(name): rows[:] = [l.rstrip("\n").split("\t") for l in open(f"tools/gramatica/{name}.tsv", encoding="utf-8")]
words = lambda t: re.findall(r"[\w']+", t.lower().replace("’", "'"))

def report(name, fix):
    found = right = alarms = bad = good = 0; out = []; t = time.time()
    for r in rows:
        correct = r[0] == "="; text = r[1] if correct else r[0]; got = fix(text)
        changed = words(got) != words(text)
        if correct:
            good += 1; alarms += changed
            if changed: out.append(f"  FALSA {text} -> {got}")
        else:
            bad += 1; found += changed; ok = any(words(got) == words(a) for a in r[1:]); right += ok
            if not ok: out.append(f"  {'mal  ' if changed else 'no ve'} {text} -> {got}")
    print(f"=== {name}: detecta {found}/{bad}, corrige bien {right}/{bad}, falsas alarmas {alarms}/{good}, {(time.time()-t)/len(rows):.2f} s por frase")
    print("\n".join(out), flush=True)

import numpy as np, onnxruntime as ort, sentencepiece
sp = sentencepiece.SentencePieceProcessor(f"{sys.argv[1]}/pieces.spm")
enc, dec = (ort.InferenceSession(f"{sys.argv[1]}/{n}.bin") for n in ("encoder", "decoder"))
print([i.name for i in enc.get_inputs()], [i.name for i in dec.get_inputs()], [o.name for o in dec.get_outputs()])
def fix(text):
    ids = np.array([sp.encode("gec: " + text) + [1]]); mask = np.ones_like(ids)
    h = enc.run(None, {"input_ids": ids, "attention_mask": mask})[0]; out = [0]
    while len(out) < 120:
        n = int(dec.run(["logits"], {"input_ids": np.array([out]), "encoder_attention_mask": mask, "encoder_hidden_states": h})[0][0, -1].argmax())
        if n == 1: break
        out.append(n)
    return sp.decode(out[1:])
for name in ("frases", "frases-nuevas"): load(name); report(f"app, {name}", fix)

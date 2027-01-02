"""Mide cuánto acierta cada corrector: errores detectados, bien corregidos y falsas alarmas."""
import re, subprocess, sys, time
rows = [l.rstrip("\n").split("\t") for l in open("tools/gramatica/frases.tsv", encoding="utf-8")]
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

if sys.argv[1] == "t5":
    from transformers import AutoModelForSeq2SeqLM, AutoTokenizer
    for name, prefix in [("Unbabel/gec-t5_small", "gec: "), ("visheratin/t5-efficient-mini-grammar-correction", ""), ("visheratin/t5-efficient-tiny-grammar-correction", "")]:
        try:
            tok = AutoTokenizer.from_pretrained(name); model = AutoModelForSeq2SeqLM.from_pretrained(name)
            def fix(text): return tok.decode(model.generate(**tok(prefix + text, return_tensors="pt"), max_length=128, num_beams=1)[0], skip_special_tokens=True)
            report(name, fix)
        except Exception as e: print(name, "FALLA", repr(e)[:300])
else:
    server = subprocess.Popen(sys.argv[2:], stdin=subprocess.PIPE, stdout=subprocess.PIPE)
    shots = [("He go to work by bus every day.", "He goes to work by bus every day."), ("Yes, with my friends.", "Yes, with my friends."), ("I have hungry because I no eat yesterday.", "I am hungry because I didn't eat yesterday."),
             ("I visited my grandmother last Sunday.", "I visited my grandmother last Sunday."), ("She is teacher and she like her job.", "She is a teacher and she likes her job."), ("Maybe tomorrow, I'm not sure.", "Maybe tomorrow, I'm not sure.")]
    ai = "<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n"
    start = "<|im_start|>system\nYou correct the English grammar of a learner. Rewrite the sentence changing only the words that are grammatically wrong. Keep the same meaning and the same words. If it is already correct, or it is a short answer, copy it exactly. Write only the sentence.<|im_end|>\n" + "".join(f"<|im_start|>user\n{a}{ai}{b}<|im_end|>\n" for a, b in shots)
    def fix(text):
        p = (start + "<|im_start|>user\n" + text + ai).encode()
        server.stdin.write(f"-60 {len(p)}\n".encode() + p); server.stdin.flush()
        return server.stdout.read(int(server.stdout.readline())).decode().strip()
    report(sys.argv[1], fix)

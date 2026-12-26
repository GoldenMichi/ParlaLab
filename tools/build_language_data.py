#!/usr/bin/env python3
"""Genera los datos de idioma que la app lleva dentro. Solo hace falta si se quieren actualizar.

  npm pack cmu-pronouncing-dictionary@3.0.0 wordnet-db@3.1.14   (y descomprimir)
  pip install wordfreq
  build_language_data.py CMU/package/index.js WORDNET/package/dict SALIDA
"""
import collections, gzip, json, os, re, sys
from wordfreq import top_n_list, zipf_frequency

cmu_js, wn, out = sys.argv[1:4]
os.makedirs(out, exist_ok=True)

def save(name, lines):
    # Texto comprimido con gzip; la extensión .dat evita que las herramientas de Android lo descompriman.
    with open(os.path.join(out, name), "wb") as raw, gzip.GzipFile(fileobj=raw, mode="wb", mtime=0) as f:
        f.write("\n".join(lines).encode())
    print(name, len(lines), "líneas,", os.path.getsize(os.path.join(out, name)) // 1024, "KB")

# ---- Pronunciaciones: palabra<TAB>PRON|PRON, con la marca de acento en las vocales ----
variants = collections.defaultdict(list)
for word, pron in re.findall(r'^\s*"?([^"\s:]+?)"?:\s*"([^"]+)"', open(cmu_js, encoding="utf8").read(), re.M):
    base = re.sub(r"\(\d+\)$", "", word)
    if re.fullmatch(r"[a-z][a-z'.-]*|'[a-z]+", base) and pron not in variants[base]:
        variants[base].append(pron)
save("pronunciation.dat", [f"{w}\t{'|'.join(p)}" for w, p in sorted(variants.items(), key=lambda x: x[0].encode())])

# ---- Significados: palabras frecuentes, sus sentidos principales y relaciones ----
words = {w for w in top_n_list("en", 30000) if re.fullmatch(r"[a-z]{2,}", w) and w in variants}
senses = collections.defaultdict(list)
for line in open(f"{wn}/index.sense"):
    key, offset, number, tags = line.split()
    lemma, rest = key.split("%")
    if lemma in words:
        pos = {"1": "n", "2": "v", "3": "a", "4": "r", "5": "a"}[rest[0]]
        senses[lemma, pos].append((int(number), int(tags), pos + offset))

data = {}
for pos, name in (("n", "noun"), ("v", "verb"), ("a", "adj"), ("r", "adv")):
    for line in open(f"{wn}/data.{name}"):
        if line.startswith("  "): continue
        f = line.split(" | ")[0].split()
        count = int(f[3], 16)
        lemmas = [re.sub(r"\(.*\)$", "", f[4 + 2 * i]).lower() for i in range(count)]
        at = 5 + 2 * count
        data[pos + f[0]] = (lemmas, [f[at + 4 * i: at + 4 * i + 4] for i in range(int(f[at - 1]))])

keep, related, opposite = collections.defaultdict(list), collections.defaultdict(set), collections.defaultdict(set)
for (lemma, pos), found in senses.items():
    found.sort()
    top = max(t for _, t, _ in found)
    for number, tags, synset in found[:5]:
        if number == 1 or (top and tags >= max(2, 0.12 * top)):
            keep[lemma].append(synset)
            lemmas, pointers = data[synset]
            for symbol, offset, p, st in pointers:
                if symbol not in ("+", "!") or st == "0000": continue
                src, dst = int(st[:2], 16) - 1, int(st[2:], 16) - 1
                if lemmas[src] != lemma: continue
                target = data[("a" if p == "s" else p) + offset][0][dst]
                if target in words and target != lemma: (related if symbol == "+" else opposite)[lemma].add(target)

number, parents = {}, {}
def ident(s): return number.setdefault(s, len(number))
queue = [s for l in sorted(keep) for s in keep[l]]
for s in queue: ident(s)
frontier = set(queue)
for _ in range(3):
    nxt = set()
    for s in frontier:
        ups = [("a" if p == "s" else p) + o for sym, o, p, _ in data[s][1] if sym in ("@", "@i", "&", "~i") and sym != "~i"]
        parents[s] = ups
        nxt |= {u for u in ups if u not in parents}
    frontier = nxt
# "p": nombre propio (Lima, Peru...)
def is_name(s): return any(symbol == "@i" for symbol, *_ in data[s][1])
lines = [" ".join([w, ",".join(str(ident(s)) for s in keep[w]), ",".join(sorted(related[w])) or "-", ",".join(sorted(opposite[w])) or "-",
                   "".join(sorted({s[0] for s in keep[w]})) + ("p" if is_name(keep[w][0]) else "")]) for w in sorted(keep)]
lines.append("#")
lines += [f"{ident(s)} {','.join(str(ident(u)) for u in ups)}" for s, ups in parents.items() if ups]
save("meaning.dat", lines)

"""Compara variantes del reconocimiento con voces reales, silencios y ruido."""
import glob, os, re, subprocess, sys, wave
import numpy as np, soundfile, io
from datasets import load_dataset, Audio
RATE = 16000
rng = np.random.default_rng(3)
os.makedirs('/tmp/w', exist_ok=True)
clips = []
for f in ('human','wake','bus','menu','reservation','breakfast'):
    x, r = soundfile.read(f'app/src/androidTest/assets/{f}.wav'); clips.append((f, x, None))
d = load_dataset('hf-internal-testing/librispeech_asr_dummy', 'clean', split='validation').cast_column('audio', Audio(decode=False))
for i, e in enumerate(d):
    a = e['audio']; x, r = soundfile.read(io.BytesIO(a['bytes']) if a['bytes'] else a['path'])
    if r == RATE and len(x) < 8 * RATE: clips.append((f'libri{i}', x, e['text']))
print(len(clips), 'voces')
def save(name, x):
    with wave.open(name, 'wb') as w: w.setnchannels(1); w.setsampwidth(2); w.setframerate(RATE); w.writeframes((np.clip(x, -1, 1) * 32767).astype('<i2').tobytes())
def room(s, level): return rng.standard_normal(int(s * RATE)) * level
def pause(x):  # una pausa larga a mitad, en el punto más silencioso
    n = len(x); mid = range(n // 3, 2 * n // 3, 160); at = min(mid, key=lambda k: float(np.sum(x[k:k + 1600] ** 2)))
    return np.concatenate([x[:at], np.zeros(int(1.5 * RATE)), x[at:]])
def make(x, kind):
    x = x / max(1e-3, np.abs(x).max()) * .5
    if kind == 'limpia': return x
    if kind == 'fin': return np.concatenate([room(.3, 0), x, room(1.8, 0)]) + room((len(x) + int(.3 * RATE) + int(1.8 * RATE)) / RATE + 1, .002)[:len(x) + int(.3 * RATE) + int(1.8 * RATE)]
    lead = {'piensa': 4, 'pausa': 1.5, 'ruido': 2, 'baja': 2}[kind]
    y = np.concatenate([np.zeros(int(lead * RATE)), pause(x) if kind in ('pausa', 'piensa') else x, np.zeros(int(1.8 * RATE))])
    if kind == 'baja': y = y * .12
    return y + room(len(y) / RATE + 1, {'ruido': .02, 'baja': .002}.get(kind, .003))[:len(y)]
kinds = ['limpia', 'fin', 'piensa', 'pausa', 'ruido', 'baja']
for n, x, _ in clips:
    for k in kinds: save(f'/tmp/w/{k}.{n}.wav', make(x, k))
def words(t): return re.sub(r"[^a-z' ]", ' ', t.lower()).split()
def wer(a, b):
    p = list(range(len(b) + 1))
    for i, x in enumerate(a, 1):
        q = [i]
        for j, y in enumerate(b, 1): q.append(min(p[j] + 1, q[-1] + 1, p[j - 1] + (x != y)))
        p = q
    return p[-1] / max(1, len(a))
def loops(w):
    best = 1
    for n in range(2, len(w) // 2 + 1):
        for a in range(len(w) - 2 * n + 1):
            t = 1
            while w[a:a + n] == w[a + t * n:a + (t + 1) * n]: t += 1
            best = max(best, t)
    return best
refs = {n: t for n, _, t in clips}
variants = {'actual': {}, 'recorta': {'RECORTA': '1'}, 'recorta+margen128': {'RECORTA': '1', 'MARGEN': '128'}, 'recorta+margen256': {'RECORTA': '1', 'MARGEN': '256'},
            'recorta+reintento': {'RECORTA': '1', 'REPITE': '1'}, 'ventana completa': {'MARGEN': '1500'}}
for v, env in variants.items():
    files = sorted(glob.glob('/tmp/w/*.wav'))
    r = subprocess.run([sys.argv[1], sys.argv[2], *files], capture_output=True, text=True, env={**os.environ, **env})
    rows = [l.split('\t') for l in r.stdout.splitlines()]
    print(f'\n## {v} ({len(rows)} de {len(files)}), bucles detectados y reintentados: {r.stderr.count("bucle:")}', flush=True)
    shown = 0
    for k in kinds:
        part = [(os.path.basename(f).split('.')[1], int(ms), t) for f, ms, t in rows if os.path.basename(f).startswith(k + '.')]
        errs = [wer(words(refs[n]), words(t)) for n, _, t in part if refs[n]]
        bad = [(n, t) for n, _, t in part if loops(words(t)) > 1]
        print(f'{k:7} bucles {len(bad):2}/{len(part)}  errores {100 * np.mean(errs):5.1f} %  {np.mean([m for _, m, _ in part]):5.0f} ms  vacías {sum(not t.strip() for _, _, t in part)}')
        for n, t in bad[:3]:
            if shown < 8: print('     ', n, '→', t[:220]); shown += 1

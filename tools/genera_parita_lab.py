#!/usr/bin/env python3
# Uso: python3 tools/genera_parita_lab.py <cartella NovelChat-LTM-Lab> core/src/test/resources/lab_parity.json
"""Genera i dati di riferimento dal codice del LTM Lab (selection, spectral_fast, lexical, consensus)."""
import sys, json
sys.path.insert(0, sys.argv[1])
import numpy as np
from ltm_lab.algorithms.selection import Selection, select
from ltm_lab.algorithms.spectral_fast import band_projector, perturb
from ltm_lab.algorithms.lexical import _tokens
from ltm_lab.algorithms.composite import consensus_decision, lexical_pool

rng = np.random.default_rng(2436)

def aniso(n, d, strength=6.0, k=3):
    common = rng.normal(size=d); common /= np.linalg.norm(common)
    topics = rng.normal(size=(k, d))
    x = strength * common + rng.normal(size=(n, d)) * 0.6 + topics[rng.integers(0, k, n)] * 1.5
    return x

out = {"bands": [], "selection": [], "lexical": [], "consensus": []}
for (n, d, solver) in [(20, 64, "dual"), (20, 64, "eigh"), (50, 64, "eigh"), (12, 48, "dual")]:
    x = aniso(n, d)
    q = x[3] + rng.normal(size=d) * 0.8
    b = band_projector(x.tolist(), d, 0.5, solver)
    tq = perturb(q, b, 0.3, 2.0, 0.2)
    xn = x / np.linalg.norm(x, axis=1, keepdims=True)
    scores = xn @ tq
    out["bands"].append({"n": n, "d": d, "solver": solver, "rows": x.tolist(), "query": q.tolist(),
                         "band_size": b.size, "omega_r": b.omega_r, "rho": b.rho,
                         "perturbed": tq.tolist(), "scores": scores.tolist()})

rules = [Selection("zscore", 3.0, 3.5), Selection("zscore", 1.0, None), Selection("relative", 0.05, 2.0),
         Selection("absolute", 0.3, None, None, 0.1), Selection("zscore", 1.5, None, None, 0.2, 5)]
for t in range(12):
    n = int(rng.integers(3, 30))
    s = rng.normal(size=n) * 0.1 + 0.5
    if t % 3 == 0: s[int(rng.integers(0, n))] += 0.6   # un candidato che spicca
    ids = [f"m{int(v):03d}" for v in rng.permutation(1000)[:n]]
    for r in rules:
        chosen, info = select(s, r, 5, ids)
        out["selection"].append({"scores": s.tolist(), "ids": ids, "rule": r.to_dict(), "limit": 5,
                                 "chosen": chosen, "abstained": info["abstained"], "z_used": info["z_used"]})

texts = ["Il perché della città è già noto", "CAFFÈ e Tè: l'ultima volta", "NullPointerException in SaveManager.write()",
         "salvataggio_file bloccato al 2° tentativo", "Straße groß ﬁne"]
for a in texts:
    out["lexical"].append({"text": a, "tokens": sorted(_tokens(a))})

for t in range(10):
    n = int(rng.integers(6, 25))
    s = rng.normal(size=n) * 0.1 + 0.5
    if t % 2 == 0: s[int(rng.integers(0, n))] += 0.5
    ids = [f"c{i:02d}" for i in range(n)]
    words = ["timeout", "salvataggio", "lock", "thread", "file", "rete", "cache", "json", "errore", "modulo"]
    contents = [" ".join(rng.choice(words, size=4)) for _ in range(n)]
    query = " ".join(rng.choice(words, size=3))
    lex = lexical_pool(query, contents, ids, 5)
    chosen, info = consensus_decision(s, ids, lex, pool=5, pool_z=2.0 if t % 3 else 0.5, lex_min=0.1, strong_z=4.0 if t % 2 else 2.0,
                                      abstain_z=3.0 if t % 4 else None)
    out["consensus"].append({"scores": s.tolist(), "ids": ids, "contents": contents, "query": query,
                             "pool": 5, "pool_z": 2.0 if t % 3 else 0.5, "lex_min": 0.1, "strong_z": 4.0 if t % 2 else 2.0,
                             "abstain_z": 3.0 if t % 4 else None,
                             "lex": {str(k): v for k, v in lex.items()}, "chosen": chosen})
json.dump(out, open(sys.argv[2], "w"))
print({k: len(v) for k, v in out.items()}, [b["band_size"] for b in out["bands"]])

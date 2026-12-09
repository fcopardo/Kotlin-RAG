"""Phase 13 step 5: fuse the original query's hits with its rewrites' and hypothetical answer's (from a dump made
with RAG_REWRITE_MODEL), and report recall@5 per half. Passages only (summary hits left out); exact matches of the
original query first. RRF k = 5: score = sum over lists of weight / (5 + rank). Usage: fuse.py <dump dir>"""
import glob, json, os, re, sys, statistics
def held(i): m = re.search(r"(\d+)$", i); return bool(m) and int(m.group(1)) % 2 == 1
def passages(hits): return [h for h in hits if not h["summary"]]
def fuse(r, w_rew, w_hyde):
    base = passages(r["hits"])
    exact = [h for h in base if h["match"] == "EXACT"]
    lists = [(base, 1.0)] + [(passages(v["hits"]), w_rew if v["kind"] == "rewrite" else w_hyde) for v in r.get("variants", [])]
    score, first = {}, {}
    for hits, w in lists:
        if w == 0: continue
        for rank, h in enumerate(hits, 1):
            score[h["pid"]] = score.get(h["pid"], 0) + w / (5 + rank); first.setdefault(h["pid"], h)
    ex = {h["pid"] for h in exact}
    order = exact + sorted((first[p] for p in score if p not in ex), key=lambda h: -score[h["pid"]])
    return [h["answers"] for h in order][:5]
VARIANTS = [("original", 0, 0), ("rewrites 0.5", 0.5, 0), ("rewrites 1", 1, 0), ("hyde 0.5", 0, 0.5), ("hyde 1", 0, 1),
            ("both 0.5", 0.5, 0.5), ("both 1", 1, 1), ("rewrites 0.5 + hyde 1", 0.5, 1)]
sets = {os.path.basename(f)[:-6]: [json.loads(l) for l in open(f)] for f in sorted(glob.glob(f"{sys.argv[1]}/*.jsonl"))}
gen = [r["gen_ms"]["rewrites"] for rs in sets.values() for r in rs if "gen_ms" in r]
hyd = [r["gen_ms"]["hyde"] for rs in sets.values() for r in rs if "gen_ms" in r]
if gen: print(f"# generation, median ms: rewrites {statistics.median(gen):.0f}, hypothetical answer {statistics.median(hyd):.0f}")
print("variant\thalf\t" + "\t".join(sets) + "\ttotal")
for name, wr, wh in VARIANTS:
    for half in ("tune", "held"):
        cells, tot, n = [], 0, 0
        for s, rows in sets.items():
            rs = [r for r in rows if held(r["id"]) == (half == "held")]
            hit = sum(any(fuse(r, wr, wh)) for r in rs); cells.append(f"{hit}/{len(rs)}"); tot += hit; n += len(rs)
        print(f"{name}\t{half}\t" + "\t".join(cells) + f"\t{tot}/{n}")

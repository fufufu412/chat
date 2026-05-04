"""测试人物关系检测能力"""
import requests
import time
import json

BASE = "http://127.0.0.1:8000/api/v1/memory"
USER = "relation_test_user"

def hr(title):
    print(f"\n{'='*70}\n  {title}\n{'='*70}")

# ── Step 0: 清空 ──
hr("Step 0: 清空数据")
requests.delete(f"{BASE}/all")
time.sleep(1)
print("  Done")

# ── Step 1: 先看当前图谱（full_api_test_user）──
hr("Step 1: 查看已有图谱 (full_api_test_user)")
r = requests.get(f"{BASE}/graph/full_api_test_user")
d = r.json()
print(f"  Nodes: {len(d.get('nodes', []))}, Edges: {len(d.get('edges', []))}")
for e in d.get("edges", [])[:15]:
    print(f"    {e['source']} --[{e['relation']}]--> {e['target']}  | {e.get('description','')}")

# ── Step 2: 添加包含人物关系的记忆 ──
hr("Step 2: 添加包含人物关系的记忆")
memories = [
    "摩尔和小明是大学室友，两人都在2020年毕业于浙江大学计算机系",
    "摩尔和张三经常一起打篮球，他们是在深圳认识的球友",
    "李四是摩尔的同事，两人在同一家公司做后端开发",
    "小明暗恋隔壁组的小红，但一直没表白",
    "张三和李四是高中同学，都来自重庆",
]

for mem in memories:
    t0 = time.time()
    r = requests.post(f"{BASE}/add", json={"user_id": USER, "content": mem})
    d = r.json()
    elapsed = (time.time() - t0) * 1000
    print(f"  [{d.get('event','?')}] {elapsed:6.0f}ms  {mem[:50]}")
    time.sleep(2)

# ── Step 3: 查看图谱 ──
hr("Step 3: 查看新图谱 (nodes + edges)")
r = requests.get(f"{BASE}/graph/{USER}")
d = r.json()
nodes = d.get("nodes", [])
edges = d.get("edges", [])
print(f"  Nodes: {len(nodes)}")
for n in nodes:
    print(f"    [{n.get('type','')}] {n.get('id','')}  {n.get('description','')[:40]}")
print(f"\n  Edges: {len(edges)}")
for e in edges:
    print(f"    {e['source']} --[{e.get('label', e.get('type', '?'))}]--> {e['target']}  | {e.get('data', {}).get('description', '')}")

# ── Step 4: 查看三元组 ──
hr("Step 4: 三元组列表")
r = requests.get(f"{BASE}/triples/{USER}")
triples = r.json()
print(f"  Count: {len(triples)}")
for t in triples:
    print(f"    {t['source_entity']} --[{t['relation']}]--> {t['target_entity']}  | {t.get('description', '')}")

# ── Step 5: 搜索人物关系 ──
hr("Step 5: 搜索人物关系")
queries = [
    ("摩尔认识哪些人", "小明|张三|李四"),
    ("谁是摩尔的同事", "李四|同事"),
    ("摩尔和小明什么关系", "室友|大学|浙江大学"),
    ("张三和李四什么关系", "高中|同学|重庆"),
    ("小明喜欢谁", "小红|暗恋"),
]
search_pass = 0
for query, keywords in queries:
    r = requests.post(f"{BASE}/search", json={
        "user_id": USER, "query": query, "limit": 3
    })
    d = r.json()
    results = d.get("results", [])
    top_text = results[0]["text"] if results else ""
    top_score = results[0]["score"] if results else 0
    hit = any(
        any(kw in res["text"] for kw in keywords.split("|"))
        for res in results
    )
    status = "\u2713" if hit else "\u2717"
    if hit:
        search_pass += 1
    print(f"  {status} '{query}'")
    print(f"      top: score={top_score:.4f}  '{top_text[:55]}'")
    for i, res in enumerate(results[1:], 2):
        print(f"      #{i}: score={res['score']:.4f}  '{res['text'][:55]}'")

# ── Step 6: 三元组搜索 ──
hr("Step 6: 三元组搜索 (entity-to-entity)")
triple_queries = [
    ("摩尔", "小明"),
    ("摩尔", "张三"),
    ("张三", "李四"),
    ("小明", "小红"),
]
for src, tgt in triple_queries:
    r = requests.post(f"{BASE}/search/triple", json={
        "user_id": USER, "source_entity": src, "target_entity": tgt
    })
    d = r.json()
    total = d.get("total", 0)
    print(f"  {src} → {tgt}: {total} results")
    for res in d.get("results", []):
        print(f"    score={res['score']:.4f}  '{res['text'][:55]}'")

# ── Summary ──
hr("SUMMARY")
print(f"  图谱: {len(nodes)} nodes, {len(edges)} edges, {len(triples)} triples")
print(f"  关系搜索准确率: {search_pass}/{len(queries)} = {search_pass/len(queries)*100:.0f}%")
print(f"  {'ALL PASS' if search_pass == len(queries) else f'{len(queries)-search_pass} FAILED'}")

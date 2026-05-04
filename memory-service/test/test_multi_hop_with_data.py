"""
检查图谱数据并测试多跳查询
"""
import requests

BASE = "http://localhost:8000/api/v1"
USER = "full_api_test_user"

# 1. 查看图谱
print("=" * 70)
print("  查看图谱数据")
print("=" * 70)
r = requests.get(f"{BASE}/memory/graph/{USER}")
d = r.json()
print(f"  Nodes: {len(d['nodes'])}")
print(f"  Edges: {len(d['edges'])}")

if d['edges']:
    print("\n  === 关系边 ===")
    for e in d['edges'][:20]:
        rel = e.get('relation_type', e.get('relation', '?'))
        desc = e.get('description', '')[:60]
        print(f"    {e['source']} --[{rel}]--> {e['target']}  |  {desc}")

# 2. 添加包含关系的记忆
print("\n" + "=" * 70)
print("  添加包含人物关系的记忆")
print("=" * 70)

memories = [
    "小明和小红是好朋友，他们经常一起吃饭",
    "小红认识李四，李四是她的同事",
    "李四和张三是大学同学",
    "张三是摩尔的室友",
]

for m in memories:
    r = requests.post(f"{BASE}/memory/add", json={
        "user_id": USER,
        "content": m,
    })
    d = r.json()
    status = "OK" if d.get('success') else "FAIL"
    print(f"  [{status}] {m[:50]}")
    if not d.get('success'):
        print(f"    Error: {d}")

# 3. 查看更新后的图谱
print("\n" + "=" * 70)
print("  更新后的图谱")
print("=" * 70)
r = requests.get(f"{BASE}/memory/graph/{USER}")
d = r.json()
print(f"  Nodes: {len(d['nodes'])}")
print(f"  Edges: {len(d['edges'])}")

if d['edges']:
    print("\n  === 关系边 ===")
    for e in d['edges'][:30]:
        rel = e.get('relation_type', e.get('relation', '?'))
        desc = e.get('description', '')[:60]
        print(f"    {e['source']} --[{rel}]--> {e['target']}  |  {desc}")

# 4. 测试多跳查询
print("\n" + "=" * 70)
print("  多跳查询测试")
print("=" * 70)

tests = [
    ("小明的朋友（1 跳）", {"source_entity": "小明", "max_hops": 1}),
    ("小明的朋友的朋友（2 跳）", {"source_entity": "小明", "max_hops": 2}),
    ("小明到摩尔的路径（最多 3 跳）", {"source_entity": "小明", "target_entity": "摩尔", "max_hops": 3}),
]

for name, payload in tests:
    payload["user_id"] = USER
    r = requests.post(f"{BASE}/memory/search/multi-hop", json=payload)
    data = r.json()
    print(f"\n  {name}:")
    print(f"    找到 {data['total']} 条路径")
    for p in data['paths'][:5]:
        path_str = " -> ".join(p['entities'])
        print(f"    [{p['length']} 跳] {path_str}")
        if p.get('relationships'):
            for rel in p['relationships']:
                print(f"           关系: {rel[:60]}")

print("\n" + "=" * 70)
print("  完成！")
print("=" * 70)

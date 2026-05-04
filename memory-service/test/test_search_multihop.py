"""
测试 /api/v1/memory/search 是否支持多跳查询
"""
import requests

BASE = "http://localhost:8000/api/v1"
USER = "full_api_test_user"

print("=" * 70)
print("  测试 /search 端点的多跳查询能力")
print("=" * 70)

# 测试 1: 直接查询"小明的朋友的朋友"
print("\n" + "=" * 70)
print("  测试 1: 语义查询 '小明的朋友的朋友'")
print("=" * 70)
r = requests.post(f"{BASE}/memory/search", json={
    "user_id": USER,
    "query": "小明的朋友的朋友是谁",
    "limit": 10
})
data = r.json()
print(f"  Status: {r.status_code}")
print(f"  找到 {data['total']} 条结果:")
for i, res in enumerate(data['results'][:5], 1):
    print(f"    #{i} score={res['score']:.4f} {res['text'][:80]}")

# 测试 2: 查询"小明认识谁"
print("\n" + "=" * 70)
print("  测试 2: 语义查询 '小明认识谁'")
print("=" * 70)
r = requests.post(f"{BASE}/memory/search", json={
    "user_id": USER,
    "query": "小明认识哪些人",
    "limit": 10
})
data = r.json()
print(f"  Status: {r.status_code}")
print(f"  找到 {data['total']} 条结果:")
for i, res in enumerate(data['results'][:5], 1):
    print(f"    #{i} score={res['score']:.4f} {res['text'][:80]}")

# 测试 3: 查询"摩尔的同事的朋友"
print("\n" + "=" * 70)
print("  测试 3: 语义查询 '摩尔的同事的朋友'")
print("=" * 70)
r = requests.post(f"{BASE}/memory/search", json={
    "user_id": USER,
    "query": "摩尔的同事的朋友",
    "limit": 10
})
data = r.json()
print(f"  Status: {r.status_code}")
print(f"  找到 {data['total']} 条结果:")
for i, res in enumerate(data['results'][:5], 1):
    print(f"    #{i} score={res['score']:.4f} {res['text'][:80]}")

# 对比：使用专门的多跳查询端点
print("\n" + "=" * 70)
print("  对比: 使用 /search/multi-hop 端点")
print("=" * 70)
r = requests.post(f"{BASE}/memory/search/multi-hop", json={
    "user_id": USER,
    "source_entity": "小明",
    "max_hops": 2
})
data = r.json()
print(f"  Status: {r.status_code}")
print(f"  找到 {data['total']} 条路径:")
for p in data['paths'][:5]:
    path_str = " -> ".join(p['entities'])
    print(f"    [{p['length']} 跳] {path_str}")

print("\n" + "=" * 70)
print("  结论")
print("=" * 70)
print("""
  /api/v1/memory/search 是语义搜索端点，不支持真正的多跳查询。
  
  它能做的是：
  - 基于文本相似度匹配记忆内容
  - 如果查询中包含"朋友的朋友"等词汇，只能找到文本中包含这些词的记忆
  - 无法在图谱中遍历关系路径
  
  真正的多跳查询需要使用：
  - POST /api/v1/memory/search/multi-hop
  - 它会在 Neo4j 图谱中执行可变长度关系匹配
  - 支持 1-5 跳的关系路径发现
""")

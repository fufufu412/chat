"""
测试智能搜索端点 - LLM 意图识别 + 自动路由
"""
import requests
import json

BASE = "http://localhost:8000/api/v1"
USER = "full_api_test_user"

print("=" * 70)
print("  智能搜索测试 - LLM 意图识别")
print("=" * 70)

tests = [
    {
        "name": "测试 1: 明确的多跳查询",
        "query": "小明的朋友的朋友是谁",
    },
    {
        "name": "测试 2: 普通语义查询",
        "query": "摩尔喜欢什么",
    },
    {
        "name": "测试 3: 路径查询",
        "query": "摩尔怎么认识小红",
    },
    {
        "name": "测试 4: 关系链查询",
        "query": "小明的朋友的同事",
    },
]

for test in tests:
    print("\n" + "=" * 70)
    print(f"  {test['name']}")
    print(f"  查询: \"{test['query']}\"")
    print("=" * 70)

    r = requests.post(f"{BASE}/memory/search/smart", json={
        "user_id": USER,
        "query": test["query"],
        "limit": 5,
        "max_hops": 3
    })

    if r.status_code != 200:
        print(f"  ❌ Status: {r.status_code}")
        print(f"  Error: {r.text}")
        continue

    data = r.json()
    intent = data["intent"]

    print(f"\n  🎯 意图识别结果:")
    print(f"     类型: {intent['intent_type']}")
    print(f"     起始实体: {intent['source_entity'] or '无'}")
    print(f"     目标实体: {intent['target_entity'] or '无'}")
    print(f"     跳数: {intent['hops']}")
    print(f"     置信度: {intent['confidence']:.2f}")
    print(f"     推理: {intent['reasoning']}")

    print(f"\n  📝 语义搜索结果 ({data['semantic_total']} 条):")
    for i, res in enumerate(data['semantic_results'][:3], 1):
        print(f"     #{i} score={res['score']:.4f} {res['text'][:70]}")

    if data['multi_hop_total'] > 0:
        print(f"\n  🔗 多跳路径结果 ({data['multi_hop_total']} 条):")
        for p in data['multi_hop_paths'][:3]:
            path_str = " -> ".join(p['entities'])
            print(f"     [{p['length']} 跳] {path_str}")
            if p.get('relationships'):
                for rel in p['relationships'][:2]:
                    print(f"            关系: {rel[:60]}")
    else:
        print(f"\n  ⚪ 无多跳路径（意图类型: {intent['intent_type']}）")

print("\n" + "=" * 70)
print("  测试完成！")
print("=" * 70)
print("""
  智能搜索端点特性:
  ✅ 1. 使用 LLM 识别查询意图
  ✅ 2. 一定执行语义搜索
  ✅ 3. 如果检测到多跳意图，额外执行图谱多跳查询
  ✅ 4. 返回意图识别结果 + 语义结果 + 多跳路径
""")

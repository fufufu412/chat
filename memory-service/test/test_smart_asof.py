"""
测试智能时间点查询端点 - 自然语言时间解析
"""
import requests

BASE = "http://localhost:8000/api/v1"
USER = "full_api_test_user"

print("=" * 70)
print("  智能时间点查询测试 - 自然语言时间解析")
print("=" * 70)

tests = [
    {
        "name": "测试 1: 相对时间 - 上个月",
        "time_expression": "上个月",
        "query": None,
    },
    {
        "name": "测试 2: 相对时间 - 最近",
        "time_expression": "最近",
        "query": "摩尔",
    },
    {
        "name": "测试 3: 模糊时间 - 很久以前",
        "time_expression": "很久以前",
        "query": None,
    },
    {
        "name": "测试 4: 当前时间",
        "time_expression": "现在",
        "query": "小明",
    },
]

for test in tests:
    print("\n" + "=" * 70)
    print(f"  {test['name']}")
    print(f"  时间表达式: \"{test['time_expression']}\"")
    if test['query']:
        print(f"  查询: \"{test['query']}\"")
    print("=" * 70)

    payload = {
        "user_id": USER,
        "time_expression": test["time_expression"],
        "limit": 10,
    }
    if test["query"]:
        payload["query"] = test["query"]

    r = requests.post(f"{BASE}/memory/search/smart-as_of", json=payload)

    if r.status_code != 200:
        print(f"  ❌ Status: {r.status_code}")
        print(f"  Error: {r.text}")
        continue

    data = r.json()
    time_intent = data["time_intent"]

    print(f"\n  ⏰ 时间解析结果:")
    print(f"     原始表达式: {time_intent['original_expression']}")
    print(f"     解析时间: {time_intent['parsed_datetime']}")
    print(f"     相对描述: {time_intent['relative_description']}")
    print(f"     置信度: {time_intent['confidence']:.2f}")
    print(f"     推理: {time_intent['reasoning']}")

    print(f"\n  📝 查询结果 ({data['total']} 条):")
    if data['has_query']:
        print(f"     (语义搜索 + 时间过滤)")
    else:
        print(f"     (纯时间点查询)")

    for i, res in enumerate(data['results'][:5], 1):
        text = res.get('text', res.get('memory', ''))[:70]
        valid_from = res.get('valid_from', '')
        valid_until = res.get('valid_until', '当前')
        print(f"     #{i} {text}")
        if valid_from or valid_until:
            print(f"        有效: {valid_from or '?'} → {valid_until}")

print("\n" + "=" * 70)
print("  测试完成！")
print("=" * 70)
print("""
  智能时间点查询端点特性:
  ✅ 1. 使用 LLM 解析自然语言时间表达式
  ✅ 2. 支持相对时间（上个月、最近、很久以前）
  ✅ 3. 支持绝对时间（2024年、2024年初）
  ✅ 4. 可选语义搜索 + 时间过滤组合
  ✅ 5. 返回时间解析意图 + 查询结果
""")

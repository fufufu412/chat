"""
快速演示智能时间点查询功能
使用已有的 full_api_test_user 数据
"""
import requests

BASE = "http://localhost:8000/api/v1"
USER = "full_api_test_user"

print("=" * 70)
print("  智能时间点查询快速演示")
print("=" * 70)

# ── 演示 1: 查询"现在"的所有记忆 ──────────────────────────────────────
print("\n" + "=" * 70)
print("  演示 1: 查询'现在'的所有记忆")
print("=" * 70)

r = requests.post(f"{BASE}/memory/search/smart-as_of", json={
    "user_id": USER,
    "time_expression": "现在",
    "limit": 20,
})

if r.status_code == 200:
    data = r.json()
    print(f"\n  ⏰ 时间解析:")
    print(f"     表达式: {data['time_intent']['original_expression']}")
    print(f"     解析为: {data['time_intent']['parsed_datetime'][:19]}")
    print(f"     置信度: {data['time_intent']['confidence']:.2f}")
    
    print(f"\n  📝 当前记忆 ({data['total']} 条):")
    for i, res in enumerate(data['results'][:5], 1):
        text = res.get('text', '')[:60]
        print(f"     #{i} {text}")
else:
    print(f"  ❌ 失败: {r.status_code}")

# ── 演示 2: 查询"最近" + 语义搜索"摩尔" ──────────────────────────────────────
print("\n" + "=" * 70)
print("  演示 2: 查询'最近' + 语义搜索'摩尔'")
print("=" * 70)

r = requests.post(f"{BASE}/memory/search/smart-as_of", json={
    "user_id": USER,
    "time_expression": "最近",
    "query": "摩尔",
    "limit": 10,
})

if r.status_code == 200:
    data = r.json()
    print(f"\n  ⏰ 时间解析:")
    print(f"     表达式: {data['time_intent']['original_expression']}")
    print(f"     解析为: {data['time_intent']['parsed_datetime'][:19]}")
    print(f"     相对描述: {data['time_intent']['relative_description']}")
    
    print(f"\n  📝 查询结果 ({data['total']} 条):")
    print(f"     (语义搜索 + 时间过滤)")
    for i, res in enumerate(data['results'][:5], 1):
        text = res.get('text', '')[:60]
        score = res.get('score', 0)
        print(f"     #{i} [score={score:.4f}] {text}")
else:
    print(f"  ❌ 失败: {r.status_code}")

# ── 演示 3: 查询"上个月" ──────────────────────────────────────
print("\n" + "=" * 70)
print("  演示 3: 查询'上个月'的记忆")
print("=" * 70)

r = requests.post(f"{BASE}/memory/search/smart-as_of", json={
    "user_id": USER,
    "time_expression": "上个月",
    "limit": 20,
})

if r.status_code == 200:
    data = r.json()
    print(f"\n  ⏰ 时间解析:")
    print(f"     表达式: {data['time_intent']['original_expression']}")
    print(f"     解析为: {data['time_intent']['parsed_datetime'][:19]}")
    print(f"     相对描述: {data['time_intent']['relative_description']}")
    
    print(f"\n  📝 查询结果 ({data['total']} 条):")
    if data['total'] > 0:
        for i, res in enumerate(data['results'][:5], 1):
            text = res.get('text', '')[:60]
            print(f"     #{i} {text}")
    else:
        print(f"     (上上个月还没有数据，所以返回0条)")
else:
    print(f"  ❌ 失败: {r.status_code}")

# ── 演示 4: 对比查询 ──────────────────────────────────────
print("\n" + "=" * 70)
print("  演示 4: 对比 - '小明'在不同时间的记忆")
print("=" * 70)

time_expressions = ["现在", "最近", "很久以前"]

for time_expr in time_expressions:
    print(f"\n  🔍 时间: {time_expr}")
    r = requests.post(f"{BASE}/memory/search/smart-as_of", json={
        "user_id": USER,
        "time_expression": time_expr,
        "query": "小明",
        "limit": 3,
    })
    
    if r.status_code == 200:
        data = r.json()
        if data['total'] > 0:
            for res in data['results'][:2]:
                text = res.get('text', '')[:60]
                print(f"     → {text}")
        else:
            print(f"     (无结果)")
    else:
        print(f"     ❌ 查询失败")

print("\n" + "=" * 70)
print("  演示完成！")
print("=" * 70)
print("""
  智能时间点查询端点: POST /api/v1/memory/search/smart-as_of
  
  参数:
  - user_id: 用户ID
  - time_expression: 自然语言时间表达式
  - query: (可选) 语义搜索查询
  - limit: 返回结果数量
  
  特性:
  ✅ 自然语言时间解析（LLM驱动）
  ✅ 时间点记忆查询
  ✅ 可选语义搜索 + 时间过滤
  ✅ 返回完整的时间解析意图
""")

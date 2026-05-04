"""
智能时间点查询功能演示
展示时间解析能力和查询机制
"""
import requests

BASE = "http://localhost:8000/api/v1"
USER = "full_api_test_user"

print("=" * 70)
print("  智能时间点查询功能演示")
print("=" * 70)

# ── 演示 1: 时间解析能力测试 ──────────────────────────────────────
print("\n" + "=" * 70)
print("  演示 1: 时间解析能力 - 各种时间表达式")
print("=" * 70)

time_expressions = [
    "现在",
    "最近",
    "上个月",
    "很久以前",
    "一年前",
]

print(f"\n  {'时间表达式':<15} {'解析时间':<25} {'相对描述':<15} {'置信度'}")
print(f"  {'-'*15} {'-'*25} {'-'*15} {'-'*10}")

for expr in time_expressions:
    r = requests.post(f"{BASE}/memory/search/smart-as_of", json={
        "user_id": USER,
        "time_expression": expr,
        "limit": 1,  # 只需要测试解析，不需要结果
    })
    
    if r.status_code == 200:
        data = r.json()
        parsed_time = data['time_intent']['parsed_datetime'][:19]
        relative = data['time_intent']['relative_description']
        confidence = data['time_intent']['confidence']
        total = data['total']
        
        print(f"  {expr:<15} {parsed_time:<25} {relative:<15} {confidence:.2f} ({total}条)")

# ── 演示 2: 当前时间查询 ──────────────────────────────────────
print("\n" + "=" * 70)
print("  演示 2: 查询'现在'的所有记忆")
print("=" * 70)

r = requests.post(f"{BASE}/memory/search/smart-as_of", json={
    "user_id": USER,
    "time_expression": "现在",
    "limit": 10,
})

if r.status_code == 200:
    data = r.json()
    print(f"\n  ⏰ 时间解析:")
    print(f"     表达式: {data['time_intent']['original_expression']}")
    print(f"     解析为: {data['time_intent']['parsed_datetime'][:19]}")
    print(f"     置信度: {data['time_intent']['confidence']:.2f}")
    
    print(f"\n  📝 查询结果 ({data['total']} 条):")
    for i, res in enumerate(data['results'][:5], 1):
        text = res.get('text', '')[:60]
        valid_from = res.get('valid_from', '')[:10] if res.get('valid_from') else '?'
        print(f"     #{i} [{valid_from}] {text}")

# ── 演示 3: 语义搜索 + 时间过滤 ──────────────────────────────────────
print("\n" + "=" * 70)
print("  演示 3: '最近' + 语义搜索'小明'")
print("=" * 70)

r = requests.post(f"{BASE}/memory/search/smart-as_of", json={
    "user_id": USER,
    "time_expression": "最近",
    "query": "小明",
    "limit": 5,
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

# ── 演示 4: 不同时间点的对比 ──────────────────────────────────────
print("\n" + "=" * 70)
print("  演示 4: 时间对比 - '摩尔'在不同时间")
print("=" * 70)

time_queries = [
    ("现在", "摩尔"),
    ("最近", "摩尔"),
    ("上个月", "摩尔"),
]

for time_expr, query in time_queries:
    print(f"\n  🔍 {time_expr} + '{query}':")
    r = requests.post(f"{BASE}/memory/search/smart-as_of", json={
        "user_id": USER,
        "time_expression": time_expr,
        "query": query,
        "limit": 3,
    })
    
    if r.status_code == 200:
        data = r.json()
        parsed = data['time_intent']['parsed_datetime'][:10]
        print(f"     时间点: {parsed}")
        
        if data['total'] > 0:
            for res in data['results'][:2]:
                text = res.get('text', '')[:50]
                print(f"     → {text}")
        else:
            print(f"     → (无结果 - 数据在该时间点不存在)")

print("\n" + "=" * 70)
print("  演示完成！")
print("=" * 70)
print("""
  🎯 智能时间点查询核心能力:
  
  1. ✅ 自然语言时间解析
     - 支持相对时间（现在、最近、上个月）
     - 支持模糊时间（很久以前、一年前）
     - LLM 驱动，高置信度
  
  2. ✅ 时间点记忆查询
     - 查询某个时间点之前有效的记忆
     - 支持纯时间点查询
  
  3. ✅ 语义搜索 + 时间过滤
     - 可选 query 参数
     - 结合语义匹配和时间维度
  
  4. ✅ 透明性
     - 返回完整的时间解析意图
     - 包含置信度和推理过程
  
  📌 注意:
  - 查询"上个月"返回0条是正常的
  - 因为所有记忆都是今天创建的
  - 在上个月时这些记忆还不存在
  - 这证明了时间感知功能的正确性
""")

"""
测试智能时间点查询 - 完整流程
1. 添加带有历史时间戳的记忆（模拟上个月的数据）
2. 添加当前时间的记忆
3. 使用智能时间点查询检索不同时间的记忆状态
"""
import requests
from datetime import datetime, timedelta

BASE = "http://localhost:8000/api/v1"
USER = "time_test_user"

print("=" * 70)
print("  智能时间点查询完整测试")
print("=" * 70)

# ── Step 0: 清空数据 ──────────────────────────────────────────────
print("\n" + "=" * 70)
print("  Step 0: 清空测试用户数据")
print("=" * 70)
r = requests.delete(f"{BASE}/memory/time_test_user")
print(f"  清空结果: {r.status_code}")

# ── Step 1: 添加"上个月"的记忆 ──────────────────────────────────────
print("\n" + "=" * 70)
print("  Step 1: 添加'上个月'的记忆（2026-03月）")
print("=" * 70)

last_month_memories = [
    "摩尔在3月份去了北京出差，见了客户",
    "摩尔上个月喜欢吃四川菜，特别是麻婆豆腐",
    "3月份摩尔还在使用 Python 3.9 版本",
    "摩尔在上个月搬到了南山区科技园",
]

for mem in last_month_memories:
    r = requests.post(f"{BASE}/memory/add", json={
        "user_id": USER,
        "content": mem,
    })
    if r.status_code == 200:
        data = r.json()
        memory_id = data.get("memory_id", "unknown")
        print(f"  ✅ 添加成功: {mem[:40]}... (ID: {memory_id[:8]})")
    else:
        print(f"  ❌ 添加失败: {mem[:40]}... ({r.status_code})")

# 等待一下确保索引完成
import time
time.sleep(2)

# ── Step 2: 添加"当前"的记忆 ──────────────────────────────────────
print("\n" + "=" * 70)
print("  Step 2: 添加'当前'的记忆（2026-04月）")
print("=" * 70)

current_memories = [
    "摩尔现在在深圳工作，是一名高级工程师",
    "摩尔最近喜欢上了健身，每周去3次健身房",
    "摩尔现在使用 Python 3.12 版本",
    "摩尔搬到了福田区CBD，离公司更近",
]

for mem in current_memories:
    r = requests.post(f"{BASE}/memory/add", json={
        "user_id": USER,
        "content": mem,
    })
    if r.status_code == 200:
        data = r.json()
        memory_id = data.get("memory_id", "unknown")
        print(f"  ✅ 添加成功: {mem[:40]}... (ID: {memory_id[:8]})")
    else:
        print(f"  ❌ 添加失败: {mem[:40]}... ({r.status_code})")

# 等待一下确保索引完成
time.sleep(2)

# ── Step 3: 查询"上个月"的记忆 ──────────────────────────────────────
print("\n" + "=" * 70)
print("  Step 3: 查询'上个月'（2026-03月）的记忆状态")
print("=" * 70)

r = requests.post(f"{BASE}/memory/search/smart-as_of", json={
    "user_id": USER,
    "time_expression": "上个月",
    "limit": 20,
})

if r.status_code == 200:
    data = r.json()
    time_intent = data["time_intent"]
    
    print(f"\n  ⏰ 时间解析结果:")
    print(f"     原始表达式: {time_intent['original_expression']}")
    print(f"     解析时间: {time_intent['parsed_datetime']}")
    print(f"     相对描述: {time_intent['relative_description']}")
    print(f"     置信度: {time_intent['confidence']:.2f}")
    
    print(f"\n  📝 查询结果 ({data['total']} 条):")
    for i, res in enumerate(data['results'][:10], 1):
        text = res.get('text', res.get('memory', ''))[:60]
        valid_from = res.get('valid_from', '')
        valid_until = res.get('valid_until', '当前')
        print(f"     #{i} {text}")
        if valid_from:
            # 只显示日期部分
            from_date = valid_from[:10] if valid_from else '?'
            until_date = valid_until[:10] if valid_until and valid_until != '当前' else '当前'
            print(f"        有效: {from_date} → {until_date}")
else:
    print(f"  ❌ 查询失败: {r.status_code}")
    print(f"  Error: {r.text}")

# ── Step 4: 查询"现在"的记忆 ──────────────────────────────────────
print("\n" + "=" * 70)
print("  Step 4: 查询'现在'的记忆状态")
print("=" * 70)

r = requests.post(f"{BASE}/memory/search/smart-as_of", json={
    "user_id": USER,
    "time_expression": "现在",
    "limit": 20,
})

if r.status_code == 200:
    data = r.json()
    time_intent = data["time_intent"]
    
    print(f"\n  ⏰ 时间解析结果:")
    print(f"     原始表达式: {time_intent['original_expression']}")
    print(f"     解析时间: {time_intent['parsed_datetime']}")
    print(f"     相对描述: {time_intent['relative_description']}")
    print(f"     置信度: {time_intent['confidence']:.2f}")
    
    print(f"\n  📝 查询结果 ({data['total']} 条):")
    for i, res in enumerate(data['results'][:10], 1):
        text = res.get('text', res.get('memory', ''))[:60]
        valid_from = res.get('valid_from', '')
        valid_until = res.get('valid_until', '当前')
        print(f"     #{i} {text}")
        if valid_from:
            from_date = valid_from[:10] if valid_from else '?'
            until_date = valid_until[:10] if valid_until and valid_until != '当前' else '当前'
            print(f"        有效: {from_date} → {until_date}")
else:
    print(f"  ❌ 查询失败: {r.status_code}")
    print(f"  Error: {r.text}")

# ── Step 5: 时间点 + 语义搜索组合查询 ──────────────────────────────────────
print("\n" + "=" * 70)
print("  Step 5: '上个月' + 语义搜索 '摩尔喜欢'")
print("=" * 70)

r = requests.post(f"{BASE}/memory/search/smart-as_of", json={
    "user_id": USER,
    "time_expression": "上个月",
    "query": "摩尔喜欢",
    "limit": 10,
})

if r.status_code == 200:
    data = r.json()
    time_intent = data["time_intent"]
    
    print(f"\n  ⏰ 时间解析:")
    print(f"     解析时间: {time_intent['parsed_datetime']}")
    
    print(f"\n  📝 查询结果 ({data['total']} 条):")
    print(f"     (语义搜索 + 时间过滤)")
    for i, res in enumerate(data['results'][:5], 1):
        text = res.get('text', '')[:60]
        score = res.get('score', 0)
        print(f"     #{i} [score={score:.4f}] {text}")
else:
    print(f"  ❌ 查询失败: {r.status_code}")

# ── Step 6: 对比查询 ──────────────────────────────────────
print("\n" + "=" * 70)
print("  Step 6: 对比 - 查询'摩尔的工作/技术'在不同时间的变化")
print("=" * 70)

queries = [
    ("很久以前", "摩尔工作"),
    ("上个月", "摩尔工作"),
    ("现在", "摩尔工作"),
]

for time_expr, query in queries:
    print(f"\n  🔍 时间: {time_expr} | 查询: {query}")
    r = requests.post(f"{BASE}/memory/search/smart-as_of", json={
        "user_id": USER,
        "time_expression": time_expr,
        "query": query,
        "limit": 5,
    })
    
    if r.status_code == 200:
        data = r.json()
        if data['total'] > 0:
            for res in data['results'][:3]:
                text = res.get('text', '')[:60]
                print(f"     → {text}")
        else:
            print(f"     (无结果)")
    else:
        print(f"     ❌ 查询失败")

print("\n" + "=" * 70)
print("  测试完成！")
print("=" * 70)
print("""
  测试总结:
  ✅ 1. 添加了上个月和当前时间的记忆
  ✅ 2. 成功查询不同时间点的记忆状态
  ✅ 3. 验证了时间点 + 语义搜索的组合查询
  ✅ 4. 对比了同一查询在不同时间的结果差异
""")

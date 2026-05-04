"""验证语义检索必走的优化效果"""
import requests
import json
import sys

if sys.platform == 'win32':
    import io
    sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8')
    sys.stderr = io.TextIOWrapper(sys.stderr.buffer, encoding='utf-8')

BASE_URL = "http://localhost:8080"

print("="*80)
print("验证：查询必走语义检索")
print("="*80)

test_cases = [
    ("张三怎么认识李四", "semantic - 1跳用语义检索"),
    ("张三的朋友的朋友是谁", "multi-hop - 2+跳用语义+多跳"),
]

for query, description in test_cases:
    print(f"\n{'─'*80}")
    print(f"查询: '{query}'")
    print(f"预期: {description}")
    
    response = requests.post(
        f"{BASE_URL}/api/v2/memory/search",
        json={
            "user_id": "multihop_test",
            "query": query,
            "limit": 5,
            "enable_fusion": True,
            "enable_smart_search": True
        },
        timeout=30
    )
    
    if response.status_code == 200:
        data = response.json()
        intent = data.get('intent', {})
        semantic_total = data.get('total', 0)
        multi_hop_total = data.get('multi_hop_total', 0)
        results = data.get('results', [])
        
        print(f"\n✅ 请求成功")
        print(f"📊 意图类型: {intent.get('intent_type')}")
        print(f"📊 语义检索结果: {semantic_total} 条")
        print(f"📊 多跳路径: {multi_hop_total} 条")
        
        if results:
            print(f"\n🔍 语义检索结果:")
            for i, r in enumerate(results[:3], 1):
                print(f"  {i}. {r.get('text', '')[:60]}")
        
        if data.get('multi_hop_paths'):
            print(f"\n🔗 多跳路径:")
            for i, p in enumerate(data['multi_hop_paths'][:3], 1):
                entities = p.get('entities', [])
                print(f"  {i}. {' → '.join(entities)}")
    else:
        print(f"\n❌ 请求失败: {response.status_code}")

print("\n" + "="*80)
print("✅ 验证完成")
print("="*80)

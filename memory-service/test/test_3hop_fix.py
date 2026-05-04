"""
测试 hops 修复后的 3跳查询
"""
import requests
import json
import sys

# Windows UTF-8 编码
if sys.platform == 'win32':
    import io
    sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8')
    sys.stderr = io.TextIOWrapper(sys.stderr.buffer, encoding='utf-8')

BASE_URL = "http://localhost:8080"

print("="*80)
print("测试 3跳查询（修复 hops 后）")
print("="*80)

# 测试 3跳查询
query = "张三怎么认识冯十一"
print(f"\n查询: '{query}'")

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
    multi_hop_paths = data.get('multi_hop_paths', [])
    multi_hop_total = data.get('multi_hop_total', 0)
    
    print(f"\n✅ 请求成功")
    print(f"📊 意图类型: {intent.get('intent_type')}")
    print(f"📊 源实体: {intent.get('source_entity')}")
    print(f"📊 目标实体: {intent.get('target_entity')}")
    print(f"📊 跳数: {intent.get('hops')}")
    print(f"📊 置信度: {intent.get('confidence')}")
    print(f"📊 多跳路径数: {multi_hop_total}")
    
    if multi_hop_paths:
        print(f"\n🔗 找到的路径:")
        for i, path in enumerate(multi_hop_paths[:3], 1):
            entities = path.get("entities", [])
            relationships = path.get("relationships", [])
            length = path.get("length", 0)
            memories = path.get("memories", [])
            
            print(f"  路径 {i}: {' → '.join(entities)}")
            print(f"    跳数: {length}")
            if relationships:
                print(f"    关系: {' → '.join([r or 'N/A' for r in relationships])}")
            if memories:
                print(f"    支持记忆: {len(memories)} 条")
        
        print(f"\n🎉 3跳查询成功！")
    else:
        print(f"\n❌ 未找到多跳路径")
        print(f"💡 注意：hops={intent.get('hops')}, 需要 hops=3 才能查询 3跳路径")
else:
    print(f"\n❌ 请求失败: {response.status_code}")
    print(response.text)

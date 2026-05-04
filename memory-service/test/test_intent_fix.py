"""测试意图识别修复"""
import requests
import json
import sys

if sys.platform == 'win32':
    import io
    sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8')
    sys.stderr = io.TextIOWrapper(sys.stderr.buffer, encoding='utf-8')

print("测试意图识别修复...")

test_queries = [
    ("张三和李四什么关系", "semantic", "张三"),
    ("张三怎么认识李四", "semantic", "张三"),
    ("张三的朋友的朋友是谁", "multi-hop", "张三"),
]

for query, expected_intent, expected_source in test_queries:
    r = requests.post(
        'http://localhost:8080/api/v2/memory/search',
        json={
            'user_id': 'perf_test',
            'query': query,
            'limit': 3,
            'enable_smart_search': True
        },
        timeout=10
    )
    
    if r.status_code == 200:
        data = r.json()
        intent = data.get('intent', {})
        actual_intent = intent.get('intent_type')
        actual_source = intent.get('source_entity')
        
        intent_ok = "✅" if actual_intent == expected_intent else "❌"
        source_ok = "✅" if actual_source == expected_source else "❌"
        
        print(f"\n查询: {query}")
        print(f"  意图: {actual_intent} {intent_ok} (期望: {expected_intent})")
        print(f"  源实体: {actual_source} {source_ok} (期望: {expected_source})")
    else:
        print(f"\n查询: {query} - 请求失败: {r.status_code}")

"""
对比测试：FastText 规则回退 vs LLM
"""
import requests
import json
import time

BASE_URL = "http://localhost:8080"

def test_fasttext_performance():
    """测试 FastText 规则回退性能"""
    print("="*80)
    print("FastText 规则回退性能测试")
    print("="*80)
    
    test_queries = [
        "张三的工作是什么",
        "张三的朋友是谁",
        "张三怎么认识李四",
        "张三的爱好",
        "张三和李四什么关系",
    ]
    
    times = []
    
    for query in test_queries:
        start_time = time.time()
        response = requests.post(
            f"{BASE_URL}/api/v2/memory/search",
            json={
                "user_id": "perf_test",
                "query": query,
                "limit": 3,
                "enable_fusion": True,
                "enable_smart_search": True
            },
            timeout=30
        )
        elapsed = time.time() - start_time
        times.append(elapsed)
        
        if response.status_code == 200:
            data = response.json()
            print(f"✅ '{query}'")
            print(f"   意图: {data.get('intent', {}).get('intent_type', 'N/A')}")
            print(f"   耗时: {elapsed:.2f} 秒")
            print(f"   推理: {data.get('intent', {}).get('reasoning', 'N/A')[:80]}...")
        else:
            print(f"❌ '{query}' - {response.status_code}")
        print()
    
    avg_time = sum(times) / len(times)
    print(f"\n📊 平均搜索时间: {avg_time:.2f} 秒")
    print(f"📊 最快: {min(times):.2f} 秒")
    print(f"📊 最慢: {max(times):.2f} 秒")


if __name__ == "__main__":
    test_fasttext_performance()

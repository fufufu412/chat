"""测试语义缓存性能"""
import requests
import time
import sys

if sys.platform == 'win32':
    import io
    sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8')
    sys.stderr = io.TextIOWrapper(sys.stderr.buffer, encoding='utf-8')

BASE_URL = "http://localhost:8080"

def test_cache_performance():
    """测试缓存性能"""
    print("="*80)
    print("语义缓存性能测试")
    print("="*80)
    
    test_queries = [
        "张三怎么认识李四",
        "张三的朋友的朋友是谁",
        "张三的工作是什么",
        "李四住在哪里",
    ]
    
    print("\n📊 第一次查询（缓存未命中）...")
    first_times = {}
    for query in test_queries:
        start = time.time()
        r = requests.post(
            f"{BASE_URL}/api/v2/memory/search",
            json={
                "user_id": "perf_test",
                "query": query,
                "limit": 5,
                "enable_smart_search": True
            },
            timeout=15
        )
        elapsed = time.time() - start
        first_times[query] = elapsed
        print(f"  '{query}': {elapsed:.2f}s")
    
    print("\n📊 第二次查询（缓存命中）...")
    second_times = {}
    for query in test_queries:
        start = time.time()
        r = requests.post(
            f"{BASE_URL}/api/v2/memory/search",
            json={
                "user_id": "perf_test",
                "query": query,
                "limit": 5,
                "enable_smart_search": True
            },
            timeout=15
        )
        elapsed = time.time() - start
        second_times[query] = elapsed
        print(f"  '{query}': {elapsed:.2f}s")
    
    print("\n📊 相似查询测试（模糊匹配）...")
    similar_queries = [
        ("张三怎么认识李四", "张三咋认识李四"),  # 编辑距离 1
        ("张三的工作是什么", "张三工作是什么"),    # 编辑距离 1
    ]
    
    for original, similar in similar_queries:
        start = time.time()
        r = requests.post(
            f"{BASE_URL}/api/v2/memory/search",
            json={
                "user_id": "perf_test",
                "query": similar,
                "limit": 5,
                "enable_smart_search": True
            },
            timeout=15
        )
        elapsed = time.time() - start
        print(f"  原始: '{original}'")
        print(f"  相似: '{similar}': {elapsed:.2f}s")
    
    print("\n📊 缓存统计...")
    r = requests.get(f"{BASE_URL}/api/v2/memory/cache/stats", timeout=5)
    if r.status_code == 200:
        stats = r.json()['cache_stats']
        print(f"  总查询数: {stats['total_queries']}")
        print(f"  命中数: {stats['hits']}")
        print(f"  未命中数: {stats['misses']}")
        print(f"  命中率: {stats['hit_rate']}")
        print(f"  缓存大小: {stats['cache_size']}/{stats['max_size']}")
    
    print("\n📊 性能对比...")
    print(f"{'查询':<25} {'首次(秒)':<12} {'二次(秒)':<12} {'提升':<10}")
    print("-"*60)
    
    total_first = 0
    total_second = 0
    
    for query in test_queries:
        first = first_times[query]
        second = second_times[query]
        improvement = ((first - second) / first * 100) if first > 0 else 0
        
        total_first += first
        total_second += second
        
        print(f"{query:<25} {first:<12.2f} {second:<12.2f} {improvement:>6.1f}%")
    
    print("-"*60)
    avg_first = total_first / len(test_queries)
    avg_second = total_second / len(test_queries)
    avg_improvement = ((avg_first - avg_second) / avg_first * 100) if avg_first > 0 else 0
    
    print(f"{'平均':<25} {avg_first:<12.2f} {avg_second:<12.2f} {avg_improvement:>6.1f}%")
    
    print("\n" + "="*80)
    print("✅ 测试完成")
    print("="*80)


if __name__ == "__main__":
    test_cache_performance()

"""快速测试缓存性能"""
import requests
import time

print("快速缓存测试...")

# 清空缓存
requests.post("http://localhost:8080/api/v2/memory/cache/clear")
print("✅ 缓存已清空\n")

# 第一次查询
query = "张三怎么认识李四"
print(f"查询: {query}")

start = time.time()
r1 = requests.post(
    "http://localhost:8080/api/v2/memory/search",
    json={"user_id": "perf_test", "query": query, "limit": 5, "enable_smart_search": True},
    timeout=15
)
t1 = time.time() - start
print(f"第1次: {t1:.3f}s (缓存未命中)")

# 第二次查询（应该命中缓存）
start = time.time()
r2 = requests.post(
    "http://localhost:8080/api/v2/memory/search",
    json={"user_id": "perf_test", "query": query, "limit": 5, "enable_smart_search": True},
    timeout=15
)
t2 = time.time() - start
print(f"第2次: {t2:.3f}s (缓存命中)")

# 第三次查询
start = time.time()
r3 = requests.post(
    "http://localhost:8080/api/v2/memory/search",
    json={"user_id": "perf_test", "query": query, "limit": 5, "enable_smart_search": True},
    timeout=15
)
t3 = time.time() - start
print(f"第3次: {t3:.3f}s (缓存命中)")

improvement = ((t1 - t2) / t1 * 100) if t1 > 0 else 0
print(f"\n📊 性能提升: {improvement:.1f}%")
print(f"📊 加速比: {t1/t2:.1f}x")

# 查看缓存统计
r = requests.get("http://localhost:8080/api/v2/memory/cache/stats")
stats = r.json()['cache_stats']
print(f"\n📊 缓存统计:")
print(f"  命中率: {stats['hit_rate']}")
print(f"  缓存大小: {stats['cache_size']}")

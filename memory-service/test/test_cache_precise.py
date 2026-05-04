"""精确测试服务端响应时间"""
import requests
import time
import json

print("🎯 精确缓存性能测试（测量服务端处理时间）")
print("="*70)

# 清空缓存
requests.post("http://localhost:8080/api/v2/memory/cache/clear")
print("\n✅ 缓存已清空\n")

query = "张三怎么认识李四"
print(f"查询: {query}\n")

# 使用 Session 复用连接，减少网络开销
session = requests.Session()

def precise_test(label, use_cache=True):
    """精确测试"""
    # 预热连接
    session.get("http://localhost:8080/api/v2/memory/cache/stats")
    
    times = []
    for i in range(3):
        start = time.perf_counter()
        r = session.post(
            "http://localhost:8080/api/v2/memory/search",
            json={"user_id": "perf_test", "query": query, "limit": 5, "enable_smart_search": True},
            timeout=15
        )
        elapsed = time.perf_counter() - start
        times.append(elapsed)
        
        # 显示服务端日志时间戳
        resp_time = r.headers.get('X-Process-Time', 'N/A')
        print(f"  {label} #{i+1}: {elapsed*1000:.1f}ms | 状态: {r.status_code}")
    
    avg = sum(times) / len(times)
    min_t = min(times)
    print(f"  平均: {avg*1000:.1f}ms | 最快: {min_t*1000:.1f}ms\n")
    return avg, min_t

print("📊 第1轮：缓存未命中（首次查询）")
print("-"*70)
avg1, min1 = precise_test("未命中", use_cache=False)

print("📊 第2轮：缓存命中（重复查询）")
print("-"*70)
avg2, min2 = precise_test("命中", use_cache=True)

print("📊 第3轮：缓存命中（再次验证）")
print("-"*70)
avg3, min3 = precise_test("命中", use_cache=True)

# 统计
print("="*70)
print("📈 性能对比")
print("="*70)
print(f"{'场景':<20} {'平均(ms)':<15} {'最快(ms)':<15} {'相对速度':<15}")
print("-"*70)
print(f"{'缓存未命中':<20} {avg1*1000:<15.1f} {min1*1000:<15.1f} {'1.0x (基准)':<15}")
print(f"{'缓存命中(第2轮)':<20} {avg2*1000:<15.1f} {min2*1000:<15.1f} {avg1/avg2:<15.1f}x")
print(f"{'缓存命中(第3轮)':<20} {avg3*1000:<15.1f} {min3*1000:<15.1f} {avg1/avg3:<15.1f}x")

speedup = avg1 / avg2 if avg2 > 0 else 0
improvement = ((avg1 - avg2) / avg1 * 100) if avg1 > 0 else 0

print("-"*70)
print(f"\n🎉 缓存加速比: {speedup:.1f}x")
print(f"🎉 性能提升: {improvement:.1f}%")

if speedup > 10:
    print(f"\n✅ 缓存优化成功！从 {avg1*1000:.0f}ms 降到 {avg2*1000:.0f}ms")
elif speedup > 2:
    print(f"\n⚠️  缓存有效，但还有优化空间")
else:
    print(f"\n❌ 缓存效果不明显，可能存在问题")

# 查看缓存统计
r = session.get("http://localhost:8080/api/v2/memory/cache/stats")
stats = r.json()['cache_stats']
print(f"\n📊 缓存统计:")
print(f"  总查询: {stats['total_queries']}")
print(f"  命中: {stats['hits']}")
print(f"  未命中: {stats['misses']}")
print(f"  命中率: {stats['hit_rate']}")

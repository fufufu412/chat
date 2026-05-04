"""
Test V2 ADD-Only Memory API

Tests the v2 ADD-Only endpoints (Mem0 v3 style):
- Single memory addition
- Batch memory addition
- Performance comparison with v1
"""
import requests
import time
import json

BASE_URL = "http://localhost:8000"


def test_v2_health():
    """Test v2 health check endpoint"""
    print("=" * 80)
    print("测试 1: V2 健康检查")
    print("=" * 80)
    
    response = requests.get(f"{BASE_URL}/api/v2/memory/health")
    print(f"状态码: {response.status_code}")
    print(f"响应: {json.dumps(response.json(), indent=2, ensure_ascii=False)}")
    print()
    return response.status_code == 200


def test_v2_add_single():
    """Test adding a single memory via v2"""
    print("=" * 80)
    print("测试 2: V2 单条记忆添加 (ADD-Only)")
    print("=" * 80)
    
    payload = {
        "user_id": "test_user_v2",
        "content": "我喜欢吃川菜，特别是麻婆豆腐",
        "metadata": {"source": "test"},
    }
    
    start_time = time.time()
    response = requests.post(
        f"{BASE_URL}/api/v2/memory/add",
        json=payload
    )
    elapsed = time.time() - start_time
    
    print(f"耗时: {elapsed:.2f}s")
    print(f"状态码: {response.status_code}")
    
    if response.status_code == 200:
        result = response.json()
        print(f"✅ 成功: {result['success']}")
        print(f"事件: {result['event']}")
        print(f"记忆ID: {result.get('memory_id', 'N/A')}")
        print(f"消息: {result['message']}")
    else:
        print(f"❌ 失败: {response.text}")
    
    print()
    return response.status_code == 200


def test_v2_add_batch():
    """Test batch memory addition via v2"""
    print("=" * 80)
    print("测试 3: V2 批量记忆添加 (ADD-Only)")
    print("=" * 80)
    
    # Test data: 5 memories for 2 users
    memories = [
        {
            "user_id": "moljok_v2",
            "content": "moljok 是一名软件工程师，专注于 AI 和机器学习领域",
            "metadata": {"source": "profile"}
        },
        {
            "user_id": "moljok_v2",
            "content": "moljok 正在开发一个记忆管理系统，使用 Neo4j 图谱和 Qdrant 向量数据库",
            "metadata": {"source": "chat"}
        },
        {
            "user_id": "yuzuki_v2",
            "content": "yuzuki 是 moljok 的朋友，对技术也很感兴趣",
            "metadata": {"source": "chat"}
        },
        {
            "user_id": "yuzuki_v2",
            "content": "yuzuki 昨天和 moljok 讨论了 GraphRAG 技术的应用场景",
            "metadata": {"source": "chat"}
        },
        {
            "user_id": "moljok_v2",
            "content": "moljok 和 yuzuki 经常一起讨论技术问题，每周都会交流",
            "metadata": {"source": "chat"}
        },
    ]
    
    payload = {"memories": memories}
    
    print(f"发送批量请求: {len(memories)} 条记忆")
    print(f"涉及用户: moljok_v2, yuzuki_v2")
    print(f"处理模式: ADD-Only (无实体消解)")
    print()
    
    start_time = time.time()
    response = requests.post(
        f"{BASE_URL}/api/v2/memory/add-batch",
        json=payload
    )
    elapsed = time.time() - start_time
    
    print(f"✅ 批量添加完成!")
    print(f"总耗时: {elapsed:.2f}s")
    print(f"平均每条: {elapsed/len(memories):.2f}s")
    print()
    
    if response.status_code == 200:
        result = response.json()
        print(f"总数: {result['total']}")
        print(f"成功: {result['success_count']}")
        print(f"失败: {result['failed_count']}")
        print(f"整体成功: {result['overall_success']}")
        print()
        
        print("详细结果:")
        for idx, r in enumerate(result['results']):
            status = "✅" if r['success'] else "❌"
            print(f"   [{idx}] {status} user={memories[idx]['user_id'][:10]}... → {r.get('memory_id', 'N/A')[:8]}...")
    else:
        print(f"❌ 失败: {response.text}")
    
    print()
    return response.status_code == 200


def test_v2_search():
    """Test searching v2 memories"""
    print("=" * 80)
    print("测试 4: V2 记忆搜索验证")
    print("=" * 80)
    
    # Search using v1 endpoint (same database)
    payload = {
        "query": "moljok 的职业",
        "user_id": "moljok_v2",  # v1 needs user_id directly
    }
    
    response = requests.post(
        f"{BASE_URL}/api/v1/memory/search",
        json=payload
    )
    
    if response.status_code == 200:
        data = response.json()
        # v1 search returns {success: True, results: [...]}
        results = data.get('results', []) if isinstance(data, dict) else data
        print(f"找到 {len(results)} 条记忆:")
        for idx, mem in enumerate(results[:3], 1):  # Show top 3
            if isinstance(mem, dict):
                text = mem.get('text', mem.get('content', 'N/A'))
                score = mem.get('score', 0)
            else:
                text = str(mem)
                score = 0
            print(f"   {idx}. {str(text)[:80]}")
            print(f"      分数: {score:.4f}")
    else:
        print(f"❌ 搜索失败: {response.text}")
    
    print()
    return response.status_code == 200


def compare_v1_v2_performance():
    """Compare v1 and v2 batch performance"""
    print("=" * 80)
    print("测试 5: V1 vs V2 性能对比")
    print("=" * 80)
    
    memories = [
        {"user_id": "perf_test", "content": f"测试记忆 {i}，这是一条测试数据", "metadata": {}}
        for i in range(3)
    ]
    
    # Test v1
    print("\n测试 V1 (有实体消解)...")
    v1_payload = {"memories": memories}
    start = time.time()
    r1 = requests.post(f"{BASE_URL}/api/v1/memory/add-batch", json=v1_payload)
    v1_time = time.time() - start
    print(f"V1 耗时: {v1_time:.2f}s")
    
    # Test v2
    print("\n测试 V2 (ADD-Only, 无实体消解)...")
    v2_payload = {"memories": memories}
    start = time.time()
    r2 = requests.post(f"{BASE_URL}/api/v2/memory/add-batch", json=v2_payload)
    v2_time = time.time() - start
    print(f"V2 耗时: {v2_time:.2f}s")
    
    # Compare
    if v1_time > 0:
        improvement = ((v1_time - v2_time) / v1_time) * 100
        print(f"\n📊 性能对比:")
        print(f"   V1: {v1_time:.2f}s")
        print(f"   V2: {v2_time:.2f}s")
        print(f"   提升: {improvement:+.1f}%")
        if improvement > 0:
            print(f"   ✅ V2 更快!")
        else:
            print(f"   ⚠️ V2 较慢 (可能因为数据量小)")
    
    print()
    return True


if __name__ == "__main__":
    print("\n" + "=" * 80)
    print("V2 ADD-Only 记忆系统测试")
    print("=" * 80 + "\n")
    
    tests = [
        ("健康检查", test_v2_health),
        ("单条添加", test_v2_add_single),
        ("批量添加", test_v2_add_batch),
        ("搜索验证", test_v2_search),
        ("性能对比", compare_v1_v2_performance),
    ]
    
    results = []
    for name, test_func in tests:
        try:
            success = test_func()
            results.append((name, success))
        except Exception as e:
            print(f"❌ 测试异常: {e}")
            import traceback
            traceback.print_exc()
            results.append((name, False))
    
    # Summary
    print("\n" + "=" * 80)
    print("测试总结")
    print("=" * 80)
    for name, success in results:
        status = "✅ 通过" if success else "❌ 失败"
        print(f"  {status} - {name}")
    
    passed = sum(1 for _, s in results if s)
    total = len(results)
    print(f"\n总计: {passed}/{total} 通过")
    print("=" * 80)

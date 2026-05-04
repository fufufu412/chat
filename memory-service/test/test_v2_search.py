"""
Test V2 Smart Search with Retrieval-Time Fusion

Tests:
1. Basic semantic search
2. Fusion scoring (semantic + recency + entity)
3. Deduplication at retrieval time
4. Time decay effect
"""
import requests
import json
import time
from datetime import datetime, timezone

BASE_URL = "http://localhost:8000"


def test_v2_basic_search():
    """Test basic V2 search with fusion"""
    print("=" * 80)
    print("测试 1: V2 基础搜索（融合排序）")
    print("=" * 80)
    
    payload = {
        "query": "moljok 的职业",
        "user_id": "moljok_v2",
        "limit": 5,
        "enable_fusion": True,
        "time_decay_factor": 0.3,
    }
    
    response = requests.post(
        f"{BASE_URL}/api/v2/memory/search",
        json=payload
    )
    
    if response.status_code == 200:
        result = response.json()
        print(f"✅ 搜索成功!")
        print(f"找到 {result['total']} 条记忆")
        print(f"融合排序: {result['fusion_enabled']}")
        print()
        
        for idx, mem in enumerate(result['results'], 1):
            print(f"[{idx}] {mem['text'][:80]}")
            print(f"    综合分数: {mem['score']:.4f}")
            print(f"    语义分数: {mem['semantic_score']:.4f}")
            print(f"    时间分数: {mem['recency_score']:.4f}")
            print(f"    实体分数: {mem['entity_score']:.4f}")
            print()
    else:
        print(f"❌ 搜索失败: {response.text}")
    
    return response.status_code == 200


def test_v2_search_no_fusion():
    """Test V2 search without fusion (pure semantic)"""
    print("=" * 80)
    print("测试 2: V2 纯语义搜索（无融合）")
    print("=" * 80)
    
    payload = {
        "query": "moljok 的职业",
        "user_id": "moljok_v2",
        "limit": 5,
        "enable_fusion": False,  # Disable fusion
    }
    
    response = requests.post(
        f"{BASE_URL}/api/v2/memory/search",
        json=payload
    )
    
    if response.status_code == 200:
        result = response.json()
        print(f"✅ 搜索成功!")
        print(f"找到 {result['total']} 条记忆")
        print()
        
        for idx, mem in enumerate(result['results'], 1):
            print(f"[{idx}] {mem['text'][:80]}")
            print(f"    分数: {mem['score']:.4f}")
            print()
    else:
        print(f"❌ 搜索失败: {response.text}")
    
    return response.status_code == 200


def test_v2_deduplication():
    """Test retrieval-time deduplication"""
    print("=" * 80)
    print("测试 3: V2 检索时去重")
    print("=" * 80)
    
    # V2 可能存储了重复记忆（ADD-Only）
    # 搜索时应该自动去重
    payload = {
        "query": "moljok",
        "user_id": "moljok_v2",
        "limit": 5,
        "enable_fusion": True,
    }
    
    response = requests.post(
        f"{BASE_URL}/api/v2/memory/search",
        json=payload
    )
    
    if response.status_code == 200:
        result = response.json()
        print(f"✅ 搜索成功!")
        print(f"返回 {result['total']} 条去重后的记忆")
        print()
        
        # Check for duplicates
        texts = [m['text'] for m in result['results']]
        unique_texts = set(texts)
        
        if len(texts) == len(unique_texts):
            print("✅ 无重复记忆")
        else:
            print(f"⚠️ 发现重复: {len(texts)} 条中有 {len(texts) - len(unique_texts)} 条重复")
        
        print()
        for idx, mem in enumerate(result['results'], 1):
            print(f"[{idx}] {mem['text'][:80]}")
            print(f"    分数: {mem['score']:.4f}")
            print()
    else:
        print(f"❌ 搜索失败: {response.text}")
    
    return response.status_code == 200


def test_fusion_explanation():
    """Test fusion explanation endpoint"""
    print("=" * 80)
    print("测试 4: 融合排序机制说明")
    print("=" * 80)
    
    response = requests.get(f"{BASE_URL}/api/v2/memory/search/explain")
    
    if response.status_code == 200:
        result = response.json()
        print("✅ 获取成功!")
        print()
        print("融合公式:")
        print(f"  {result['fusion_formula']}")
        print()
        print("权重分配:")
        for key, value in result['weights'].items():
            print(f"  {key}: {value}")
        print()
        print("时间衰减:")
        print(f"  公式: {result['recency_decay']['formula']}")
        print(f"  半衰期: {result['recency_decay']['half_life']}")
        print()
        print("示例:")
        for key, value in result['recency_decay']['examples'].items():
            print(f"  {key}: {value}")
    else:
        print(f"❌ 获取失败: {response.text}")
    
    return response.status_code == 200


def compare_v1_v2_search():
    """Compare V1 and V2 search results"""
    print("=" * 80)
    print("测试 5: V1 vs V2 搜索对比")
    print("=" * 80)
    
    query = "moljok 的职业"
    user_id = "moljok_v2"
    
    # V1 search
    print("\nV1 搜索（写入时消解）:")
    v1_payload = {
        "query": query,
        "user_id": user_id,
        "limit": 5,
    }
    r1 = requests.post(f"{BASE_URL}/api/v1/memory/search", json=v1_payload)
    
    if r1.status_code == 200:
        v1_results = r1.json().get('results', [])
        print(f"  找到 {len(v1_results)} 条记忆")
        for idx, mem in enumerate(v1_results[:3], 1):
            print(f"  [{idx}] {mem.get('text', '')[:60]} (score: {mem.get('score', 0):.4f})")
    
    # V2 search
    print("\nV2 搜索（检索时融合）:")
    v2_payload = {
        "query": query,
        "user_id": user_id,
        "limit": 5,
        "enable_fusion": True,
    }
    r2 = requests.post(f"{BASE_URL}/api/v2/memory/search", json=v2_payload)
    
    if r2.status_code == 200:
        v2_results = r2.json().get('results', [])
        print(f"  找到 {len(v2_results)} 条记忆")
        for idx, mem in enumerate(v2_results[:3], 1):
            print(f"  [{idx}] {mem.get('text', '')[:60]} (score: {mem.get('score', 0):.4f})")
            print(f"       语义={mem.get('semantic_score', 0):.3f}, 时间={mem.get('recency_score', 0):.3f}, 实体={mem.get('entity_score', 0):.3f}")
    
    print()
    return r1.status_code == 200 and r2.status_code == 200


if __name__ == "__main__":
    print("\n" + "=" * 80)
    print("V2 智能搜索测试（检索时融合）")
    print("=" * 80 + "\n")
    
    tests = [
        ("基础搜索", test_v2_basic_search),
        ("纯语义搜索", test_v2_search_no_fusion),
        ("检索时去重", test_v2_deduplication),
        ("融合机制说明", test_fusion_explanation),
        ("V1 vs V2 对比", compare_v1_v2_search),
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

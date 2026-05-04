"""
完整性能测试 - 记录所有时间开销
"""
import requests
import json
import time
import sys

if sys.platform == 'win32':
    import io
    sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8')
    sys.stderr = io.TextIOWrapper(sys.stderr.buffer, encoding='utf-8')

BASE_URL = "http://localhost:8080"

def add_test_data():
    """添加测试数据"""
    print("\n" + "="*80)
    print("步骤 1: 添加测试数据")
    print("="*80)
    
    memories = [
        # 张三的直接关系
        {"user_id": "perf_test", "content": "我是张三，住在深圳"},
        {"user_id": "perf_test", "content": "我的朋友李四是医生，在北京工作"},
        {"user_id": "perf_test", "content": "我的朋友王五是老师，在上海工作"},
        {"user_id": "perf_test", "content": "我的同事赵六是工程师"},
        
        # 李四的关系（2跳）
        {"user_id": "perf_test", "content": "李四的朋友孙七是律师"},
        {"user_id": "perf_test", "content": "李四的同学周八是设计师"},
        
        # 王五的关系（2跳）
        {"user_id": "perf_test", "content": "王五的朋友吴九是产品经理"},
        {"user_id": "perf_test", "content": "王五的同事郑十是数据分析师"},
        
        # 3跳关系
        {"user_id": "perf_test", "content": "孙七的朋友冯十一是会计师"},
        {"user_id": "perf_test", "content": "周八的同事陈十二是建筑师"},
    ]
    
    print(f"\n📤 添加 {len(memories)} 条记忆...")
    
    start_time = time.time()
    response = requests.post(
        f"{BASE_URL}/api/v2/memory/add-batch",
        json={"memories": memories},
        timeout=60
    )
    elapsed = time.time() - start_time
    
    if response.status_code == 200:
        data = response.json()
        print(f"✅ 添加成功: {data.get('success_count', 0)}/{data.get('total', 0)}")
        print(f"⏱️  耗时: {elapsed:.2f} 秒")
        return True
    else:
        print(f"❌ 添加失败: {response.status_code}")
        return False


def test_query_performance(query, description, expected_intent):
    """测试单个查询的性能"""
    print(f"\n{'─'*80}")
    print(f"测试: {description}")
    print(f"查询: '{query}'")
    print(f"预期意图: {expected_intent}")
    
    # 记录总时间
    start_time = time.time()
    
    response = requests.post(
        f"{BASE_URL}/api/v2/memory/search",
        json={
            "user_id": "perf_test",
            "query": query,
            "limit": 5,
            "enable_fusion": True,
            "enable_smart_search": True
        },
        timeout=30
    )
    
    total_time = time.time() - start_time
    
    if response.status_code == 200:
        data = response.json()
        intent = data.get('intent', {})
        semantic_total = data.get('total', 0)
        multi_hop_total = data.get('multi_hop_total', 0)
        results = data.get('results', [])
        multi_hop_paths = data.get('multi_hop_paths', [])
        
        # 验证意图识别
        actual_intent = intent.get('intent_type', 'unknown')
        intent_match = "✅" if actual_intent == expected_intent else "❌"
        
        print(f"\n✅ 请求成功")
        print(f"⏱️  总耗时: {total_time:.2f} 秒")
        print(f"📊 意图识别: {actual_intent} {intent_match}")
        print(f"📊 语义检索结果: {semantic_total} 条")
        print(f"📊 多跳路径: {multi_hop_total} 条")
        
        if results:
            print(f"\n🔍 语义检索结果 (Top 3):")
            for i, r in enumerate(results[:3], 1):
                print(f"  {i}. {r.get('text', '')[:60]} (score: {r.get('score', 0):.3f})")
        
        if multi_hop_paths:
            print(f"\n🔗 多跳路径 (Top 3):")
            for i, p in enumerate(multi_hop_paths[:3], 1):
                entities = p.get('entities', [])
                length = p.get('length', 0)
                memories = p.get('memories', [])
                print(f"  {i}. {' → '.join(entities)} ({length}跳, {len(memories)}条支持记忆)")
        
        return {
            "query": query,
            "description": description,
            "total_time": total_time,
            "intent_match": actual_intent == expected_intent,
            "semantic_results": semantic_total,
            "multi_hop_paths": multi_hop_total,
        }
    else:
        print(f"\n❌ 请求失败: {response.status_code}")
        print(f"⏱️  总耗时: {total_time:.2f} 秒")
        return {
            "query": query,
            "description": description,
            "total_time": total_time,
            "intent_match": False,
            "semantic_results": 0,
            "multi_hop_paths": 0,
        }


def print_summary(results):
    """打印性能测试总结"""
    print("\n" + "="*80)
    print("📊 性能测试总结")
    print("="*80)
    
    print(f"\n{'测试项':<30} {'耗时(秒)':<12} {'意图':<12} {'语义结果':<10} {'多跳路径':<10} {'状态':<8}")
    print("-"*80)
    
    total_time = 0
    success_count = 0
    intent_correct = 0
    
    for r in results:
        status = "✅" if r['intent_match'] else "❌"
        intent_type = "semantic" if r['semantic_results'] > 0 and r['multi_hop_paths'] == 0 else "multi-hop"
        
        print(f"{r['description']:<30} {r['total_time']:<12.2f} {intent_type:<12} {r['semantic_results']:<10} {r['multi_hop_paths']:<10} {status:<8}")
        
        total_time += r['total_time']
        if r['semantic_results'] > 0:
            success_count += 1
        if r['intent_match']:
            intent_correct += 1
    
    print("-"*80)
    avg_time = total_time / len(results) if results else 0
    success_rate = (success_count / len(results) * 100) if results else 0
    intent_accuracy = (intent_correct / len(results) * 100) if results else 0
    
    print(f"{'平均':<30} {avg_time:<12.2f}")
    print(f"\n📈 统计:")
    print(f"  - 总查询数: {len(results)}")
    print(f"  - 成功率: {success_count}/{len(results)} ({success_rate:.1f}%)")
    print(f"  - 意图识别准确率: {intent_correct}/{len(results)} ({intent_accuracy:.1f}%)")
    print(f"  - 平均查询时间: {avg_time:.2f} 秒")
    print(f"  - 总耗时: {total_time:.2f} 秒")


def main():
    """主测试流程"""
    print("\n🚀" * 40)
    print("完整性能测试 - 语义检索必走 + 多跳按需执行")
    print("🚀" * 40)
    
    # 步骤 1: 添加数据
    if not add_test_data():
        print("\n❌ 数据添加失败，退出测试")
        return
    
    print("\n⏳ 等待数据索引...")
    time.sleep(3)
    
    # 步骤 2: 测试查询性能
    print("\n" + "="*80)
    print("步骤 2: 测试查询性能")
    print("="*80)
    
    test_cases = [
        # 单跳查询 - 应该用语义检索
        ("张三怎么认识李四", "单跳查询 (1跳)", "semantic"),
        ("张三和李四什么关系", "单跳查询 (1跳)", "semantic"),
        
        # 多跳查询 - 应该用多跳查询
        ("张三的朋友的朋友是谁", "多跳查询 (2+跳)", "multi-hop"),
        ("张三的同事的朋友", "多跳查询 (2+跳)", "multi-hop"),
        
        # 语义查询 - 只用语义检索
        ("张三的工作是什么", "纯语义查询", "semantic"),
        ("李四住在哪里", "纯语义查询", "semantic"),
        
        # 复杂多跳
        ("张三怎么认识冯十一", "复杂多跳 (3跳)", "semantic"),  # 没有明确多跳关键词，用语义
        ("张三通过谁认识冯十一", "复杂多跳 (3跳)", "multi-hop"),  # 有"通过"关键词
    ]
    
    results = []
    for query, description, expected_intent in test_cases:
        result = test_query_performance(query, description, expected_intent)
        results.append(result)
    
    # 步骤 3: 打印总结
    print_summary(results)
    
    print("\n" + "="*80)
    print("✅ 测试完成")
    print("="*80)


if __name__ == "__main__":
    main()

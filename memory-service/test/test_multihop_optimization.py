"""
测试多跳查询优化效果
"""
import requests
import json
import time
import sys

# Windows UTF-8 编码
if sys.platform == 'win32':
    import io
    sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8')
    sys.stderr = io.TextIOWrapper(sys.stderr.buffer, encoding='utf-8')

BASE_URL = "http://localhost:8080"


def add_rich_test_data():
    """添加包含丰富关系链的测试数据"""
    print("\n" + "="*80)
    print("步骤 1: 添加丰富的关系数据")
    print("="*80)
    
    memories = [
        # 张三的直接关系
        {"user_id": "multihop_test", "content": "我是张三，住在深圳"},
        {"user_id": "multihop_test", "content": "我的朋友李四是医生，在北京工作"},
        {"user_id": "multihop_test", "content": "我的朋友王五是老师，在上海工作"},
        {"user_id": "multihop_test", "content": "我的同事赵六是工程师"},
        
        # 李四的关系（2跳）
        {"user_id": "multihop_test", "content": "李四的朋友孙七是律师"},
        {"user_id": "multihop_test", "content": "李四的同学周八是设计师"},
        
        # 王五的关系（2跳）
        {"user_id": "multihop_test", "content": "王五的朋友吴九是产品经理"},
        {"user_id": "multihop_test", "content": "王五的同事郑十是数据分析师"},
        
        # 3跳关系
        {"user_id": "multihop_test", "content": "孙七的朋友冯十一是会计师"},
        {"user_id": "multihop_test", "content": "周八的同事陈十二是建筑师"},
    ]
    
    print(f"\n📤 添加 {len(memories)} 条记忆（构建关系链）...")
    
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


def test_multi_hop_with_target():
    """测试指定目标实体的多跳查询"""
    print("\n" + "="*80)
    print("步骤 2: 测试指定目标的多跳查询")
    print("="*80)
    
    test_cases = [
        {
            "query": "张三怎么认识李四",
            "expected_hops": 1,
            "description": "1跳：张三 → 李四（直接朋友）"
        },
        {
            "query": "张三怎么认识孙七",
            "expected_hops": 2,
            "description": "2跳：张三 → 李四 → 孙七"
        },
        {
            "query": "张三怎么认识冯十一",
            "expected_hops": 3,
            "description": "3跳：张三 → 李四 → 孙七 → 冯十一"
        },
    ]
    
    results = []
    
    for i, test_case in enumerate(test_cases, 1):
        print(f"\n{'─'*80}")
        print(f"测试 {i}: {test_case['description']}")
        print(f"查询: '{test_case['query']}'")
        
        start_time = time.time()
        response = requests.post(
            f"{BASE_URL}/api/v2/memory/search",
            json={
                "user_id": "multihop_test",
                "query": test_case["query"],
                "limit": 5,
                "enable_fusion": True,
                "enable_smart_search": True
            },
            timeout=30
        )
        elapsed = time.time() - start_time
        
        if response.status_code == 200:
            data = response.json()
            multi_hop_paths = data.get("multi_hop_paths", [])
            multi_hop_total = data.get("multi_hop_total", 0)
            
            print(f"✅ 成功")
            print(f"⏱️  耗时: {elapsed:.2f} 秒")
            print(f"📊 意图类型: {data.get('intent', {}).get('intent_type', 'N/A')}")
            print(f"📊 源实体: {data.get('intent', {}).get('source_entity', 'N/A')}")
            print(f"📊 目标实体: {data.get('intent', {}).get('target_entity', 'N/A')}")
            print(f"📊 多跳路径数: {multi_hop_total}")
            
            if multi_hop_paths:
                print(f"\n🔗 找到的路径:")
                for j, path in enumerate(multi_hop_paths[:3], 1):
                    entities = path.get("entities", [])
                    relationships = path.get("relationships", [])
                    length = path.get("length", 0)
                    memories = path.get("memories", [])
                    
                    print(f"  路径 {j}: {' → '.join(entities)}")
                    print(f"    跳数: {length}")
                    if relationships:
                        print(f"    关系: {' → '.join([r or 'N/A' for r in relationships])}")
                    if memories:
                        print(f"    支持记忆: {len(memories)} 条")
                
                results.append({
                    "test": test_case["description"],
                    "success": True,
                    "time": elapsed,
                    "paths_found": multi_hop_total
                })
            else:
                print(f"⚠️  未找到多跳路径")
                results.append({
                    "test": test_case["description"],
                    "success": False,
                    "time": elapsed,
                    "paths_found": 0
                })
        else:
            print(f"❌ 失败: {response.status_code}")
            print(f"⏱️  耗时: {elapsed:.2f} 秒")
            results.append({
                "test": test_case["description"],
                "success": False,
                "time": elapsed,
                "paths_found": 0
            })
    
    return results


def test_multi_hop_without_target():
    """测试不指定目标的多跳查询（探索所有可达实体）"""
    print("\n" + "="*80)
    print("步骤 3: 测试探索式多跳查询（无目标实体）")
    print("="*80)
    
    query = "张三的朋友有哪些"
    print(f"\n🔍 查询: '{query}'")
    print("预期: 返回张三的所有朋友（1跳）和朋友的朋友（2跳）")
    
    start_time = time.time()
    response = requests.post(
        f"{BASE_URL}/api/v2/memory/search",
        json={
            "user_id": "multihop_test",
            "query": query,
            "limit": 10,
            "enable_fusion": True,
            "enable_smart_search": True
        },
        timeout=30
    )
    elapsed = time.time() - start_time
    
    if response.status_code == 200:
        data = response.json()
        multi_hop_paths = data.get("multi_hop_paths", [])
        multi_hop_total = data.get("multi_hop_total", 0)
        
        print(f"✅ 成功")
        print(f"⏱️  耗时: {elapsed:.2f} 秒")
        print(f"📊 意图类型: {data.get('intent', {}).get('intent_type', 'N/A')}")
        print(f"📊 源实体: {data.get('intent', {}).get('source_entity', 'N/A')}")
        print(f"📊 多跳路径数: {multi_hop_total}")
        
        if multi_hop_paths:
            print(f"\n🔗 探索到的实体:")
            
            # 按跳数分组
            hop_1 = [p for p in multi_hop_paths if p.get("length") == 1]
            hop_2 = [p for p in multi_hop_paths if p.get("length") == 2]
            hop_3 = [p for p in multi_hop_paths if p.get("length") == 3]
            
            if hop_1:
                print(f"\n  1跳（直接朋友，{len(hop_1)} 个）:")
                for path in hop_1[:5]:
                    entities = path.get("entities", [])
                    if len(entities) >= 2:
                        print(f"    - {entities[1]}")
            
            if hop_2:
                print(f"\n  2跳（朋友的朋友，{len(hop_2)} 个）:")
                for path in hop_2[:5]:
                    entities = path.get("entities", [])
                    relationships = path.get("relationships", [])
                    if len(entities) >= 3:
                        rel_text = relationships[1] if len(relationships) > 1 and relationships[1] else "关系"
                        print(f"    - {entities[2]} (通过 {entities[1]} {rel_text})")
            
            if hop_3:
                print(f"\n  3跳（{len(hop_3)} 个）:")
                for path in hop_3[:3]:
                    entities = path.get("entities", [])
                    if len(entities) >= 4:
                        print(f"    - {' → '.join(entities)}")
            
            return {
                "success": True,
                "time": elapsed,
                "total_paths": multi_hop_total,
                "hop_1": len(hop_1),
                "hop_2": len(hop_2),
                "hop_3": len(hop_3)
            }
        else:
            print(f"⚠️  未找到多跳路径")
            return {
                "success": False,
                "time": elapsed,
                "total_paths": 0
            }
    else:
        print(f"❌ 失败: {response.status_code}")
        return {
            "success": False,
            "time": elapsed,
            "total_paths": 0
        }


def print_summary(target_results, explore_result, add_time):
    """打印性能总结"""
    print("\n" + "="*80)
    print("多跳查询优化测试总结")
    print("="*80)
    
    # 指定目标查询总结
    print(f"\n📊 指定目标查询 ({len(target_results)} 个测试):")
    print(f"{'测试项':<30} {'耗时(秒)':<12} {'路径数':<10} {'状态':<10}")
    print("-" * 80)
    
    success_count = 0
    total_time = 0
    
    for result in target_results:
        status = "✅ 成功" if result["success"] else "❌ 失败"
        if result["success"]:
            success_count += 1
        total_time += result["time"]
        
        print(f"{result['test']:<30} {result['time']:<12.2f} {result['paths_found']:<10} {status:<10}")
    
    print("-" * 80)
    avg_time = total_time / len(target_results) if target_results else 0
    print(f"{'平均':<30} {avg_time:<12.2f} {'-':<10} {'成功率: ' + str(success_count) + '/' + str(len(target_results)):<10}")
    
    # 探索式查询总结
    if explore_result:
        print(f"\n📊 探索式查询:")
        status = "✅ 成功" if explore_result["success"] else "❌ 失败"
        print(f"  耗时: {explore_result['time']:.2f} 秒")
        print(f"  总路径数: {explore_result['total_paths']}")
        if explore_result.get('hop_1'):
            print(f"  1跳: {explore_result['hop_1']} 个")
        if explore_result.get('hop_2'):
            print(f"  2跳: {explore_result['hop_2']} 个")
        if explore_result.get('hop_3'):
            print(f"  3跳: {explore_result['hop_3']} 个")
    
    # 性能对比
    print(f"\n💡 优化效果:")
    print(f"  - 批量添加数据: {add_time:.2f} 秒")
    print(f"  - 平均多跳查询: {avg_time:.2f} 秒")
    print(f"  - 成功率: {success_count}/{len(target_results)} ({success_count/len(target_results)*100:.1f}%)")
    print(f"\n  优化点:")
    print(f"  ✅ 使用 BFS 替代变长路径匹配（避免路径爆炸）")
    print(f"  ✅ 批量查询支持记忆（减少 N+1 问题）")
    print(f"  ✅ 限制最大跳数为 3（防止过度查询）")
    print(f"  ✅ 分层 UNION 查询（提高可读性和性能）")


def main():
    """运行完整测试流程"""
    print("\n" + "🚀" * 40)
    print("多跳查询优化测试")
    print("🚀" * 40)
    
    # 步骤 1: 添加测试数据
    start_time = time.time()
    if not add_rich_test_data():
        print("\n❌ 添加测试数据失败，终止测试")
        return
    add_time = time.time() - start_time
    
    # 等待数据索引
    print("\n⏳ 等待数据索引...")
    time.sleep(2)
    
    # 步骤 2: 测试指定目标的多跳查询
    target_results = test_multi_hop_with_target()
    
    # 步骤 3: 测试探索式多跳查询
    explore_result = test_multi_hop_without_target()
    
    # 打印总结
    print_summary(target_results, explore_result, add_time)
    
    print("\n" + "="*80)
    print("✅ 测试完成")
    print("="*80)


if __name__ == "__main__":
    main()

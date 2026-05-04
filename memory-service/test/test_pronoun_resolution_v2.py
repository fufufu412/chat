"""
测试代词解析对检索正确率的影响

实验设计：
1. 清空数据
2. 使用 V2 添加带代词的记忆（不使用代词解析）
3. 使用 V2 搜索测试检索效果
4. 清空数据
5. 使用 V1 添加带代词的记忆（使用代词解析）
6. 使用 V1 搜索测试检索效果
7. 对比结果
"""
import requests
import json
import time

BASE_URL = "http://localhost:8080"

# 测试数据：包含代词的记忆
TEST_MEMORIES = [
    {"user_id": "pronoun_v2", "content": "我是张三，住在深圳"},  # 建立身份
    {"user_id": "pronoun_v2", "content": "我昨天去了北京出差"},  # 代词"我"
    {"user_id": "pronoun_v2", "content": "我的朋友李四是医生"},  # 朋友关系
    {"user_id": "pronoun_v2", "content": "我喜欢打篮球和游泳"},  # 爱好
    {"user_id": "pronoun_v2", "content": "我的工作是在腾讯做软件工程师"},  # 工作
]

# 测试查询
TEST_QUERIES = [
    {
        "query": "张三的工作",
        "expected_keywords": ["腾讯", "软件工程师"],
        "description": "查询工作信息"
    },
    {
        "query": "张三住在哪里",
        "expected_keywords": ["深圳"],
        "description": "查询住址"
    },
    {
        "query": "张三的爱好",
        "expected_keywords": ["篮球", "游泳"],
        "description": "查询爱好"
    },
    {
        "query": "张三去了哪里",
        "expected_keywords": ["北京"],
        "description": "查询行程"
    },
    {
        "query": "张三的朋友",
        "expected_keywords": ["李四", "医生"],
        "description": "查询朋友"
    },
]


def clear_user_memories_v2(user_id):
    """清空 V2 用户的所有记忆"""
    print(f"\n🧹 清空 {user_id} 的记忆（V2）...")
    
    # 搜索所有记忆
    resp = requests.post(
        f"{BASE_URL}/api/v2/memory/search",
        json={
            "user_id": user_id,
            "query": "test",  # 使用非空查询
            "limit": 100,
            "enable_fusion": False  # 禁用融合，获取所有结果
        }
    )
    
    if resp.status_code == 200:
        data = resp.json()
        memories = data.get('results', [])
        print(f"  找到 {len(memories)} 条记忆")
        
        # V2 没有删除接口，跳过删除
        if memories:
            print(f"  ⚠️  V2 记忆需要手动清理（通过 Qdrant/Neo4j）")
    else:
        print(f"  ⚠️  查询失败: {resp.status_code}")


def add_memories_v2():
    """使用 V2 添加记忆（不使用代词解析）"""
    print("\n" + "="*80)
    print("实验 1: V2 批量添加（不使用代词解析）")
    print("="*80)
    
    print(f"\n📤 添加 {len(TEST_MEMORIES)} 条记忆...")
    response = requests.post(
        f"{BASE_URL}/api/v2/memory/add-batch",
        json={"memories": TEST_MEMORIES},
        timeout=120
    )
    
    if response.status_code == 200:
        data = response.json()
        success = data.get('success_count', 0)
        total = data.get('total', 0)
        print(f"✅ 成功添加 {success}/{total} 条记忆")
        return success > 0
    else:
        print(f"❌ 添加失败: {response.status_code}")
        print(f"   {response.text}")
        return False


def add_memories_v1():
    """使用 V1 添加记忆（使用代词解析）"""
    print("\n" + "="*80)
    print("实验 2: V1 批量添加（使用代词解析）")
    print("="*80)
    
    memories_v1 = [
        {
            "user_id": "pronoun_v1",
            "content": mem["content"],
            "metadata": mem.get("metadata")
        }
        for mem in TEST_MEMORIES
    ]
    
    print(f"\n📤 添加 {len(memories_v1)} 条记忆...")
    response = requests.post(
        f"{BASE_URL}/api/v1/memory/add-batch",
        json={"memories": memories_v1},
        timeout=120
    )
    
    if response.status_code == 200:
        data = response.json()
        success = data.get('success_count', 0)
        total = data.get('total', 0)
        print(f"✅ 成功添加 {success}/{total} 条记忆")
        return success > 0
    else:
        print(f"❌ 添加失败: {response.status_code}")
        print(f"   {response.text}")
        return False


def search_v2(user_id, query, limit=3):
    """V2 搜索"""
    response = requests.post(
        f"{BASE_URL}/api/v2/memory/search",
        json={
            "user_id": user_id,
            "query": query,
            "limit": limit,
            "enable_fusion": True
        },
        timeout=30
    )
    
    if response.status_code == 200:
        data = response.json()
        results = data.get('results', [])
        return results
    else:
        print(f"  ⚠️  V2 搜索失败: {response.status_code}")
        return []


def search_v1(user_id, query, limit=3):
    """V1 搜索"""
    response = requests.post(
        f"{BASE_URL}/api/v1/memory/search",
        json={
            "user_id": user_id,
            "query": query,
            "limit": limit,
            "current_only": True
        },
        timeout=30
    )
    
    if response.status_code == 200:
        data = response.json()
        results = data.get('results', [])
        return results
    else:
        print(f"  ⚠️  V1 搜索失败: {response.status_code}")
        return []


def test_retrieval_with_v2(user_id, experiment_name):
    """使用 V2 搜索测试检索效果"""
    print(f"\n🔍 测试 {experiment_name} 的检索效果（V2 搜索）...")
    
    results = []
    
    for i, test in enumerate(TEST_QUERIES, 1):
        print(f"\n  测试 {i}: {test['description']}")
        print(f"    查询: '{test['query']}'")
        print(f"    期望关键词: {test['expected_keywords']}")
        
        # 搜索
        memories = search_v2(user_id, test['query'], limit=3)
        
        if memories:
            # 提取返回的记忆内容
            returned_texts = []
            for mem in memories:
                # V2 返回格式：memory_id, text, score, ...
                text = mem.get('text', '')
                if text:
                    returned_texts.append(text)
            
            # 检查是否包含期望的关键词
            found_keywords = []
            for keyword in test['expected_keywords']:
                for text in returned_texts:
                    if keyword in text:
                        found_keywords.append(keyword)
                        break
            
            # 计算准确率
            accuracy = len(found_keywords) / len(test['expected_keywords']) if test['expected_keywords'] else 0
            
            print(f"    返回 {len(returned_texts)} 条结果")
            if returned_texts:
                print(f"    结果: {returned_texts[:2]}")
            print(f"    找到关键词: {found_keywords}/{test['expected_keywords']}")
            print(f"    准确率: {accuracy:.0%}")
            
            results.append({
                "query": test['query'],
                "description": test['description'],
                "accuracy": accuracy,
                "found": found_keywords,
                "expected": test['expected_keywords']
            })
        else:
            print(f"    ❌ 无结果")
            results.append({
                "query": test['query'],
                "description": test['description'],
                "accuracy": 0,
                "found": [],
                "expected": test['expected_keywords']
            })
    
    # 计算平均准确率
    avg_accuracy = sum(r['accuracy'] for r in results) / len(results) if results else 0
    print(f"\n  📊 平均准确率: {avg_accuracy:.0%}")
    
    return results, avg_accuracy


def test_retrieval_with_v1(user_id, experiment_name):
    """使用 V1 搜索测试检索效果"""
    print(f"\n🔍 测试 {experiment_name} 的检索效果（V1 搜索）...")
    
    results = []
    
    for i, test in enumerate(TEST_QUERIES, 1):
        print(f"\n  测试 {i}: {test['description']}")
        print(f"    查询: '{test['query']}'")
        print(f"    期望关键词: {test['expected_keywords']}")
        
        # 搜索
        memories = search_v1(user_id, test['query'], limit=3)
        
        if memories:
            # 提取返回的记忆内容
            returned_texts = []
            for mem in memories:
                # V1 返回格式：memory_id, text, score, ...
                text = mem.get('text', '')
                if text:
                    returned_texts.append(text)
            
            # 检查是否包含期望的关键词
            found_keywords = []
            for keyword in test['expected_keywords']:
                for text in returned_texts:
                    if keyword in text:
                        found_keywords.append(keyword)
                        break
            
            # 计算准确率
            accuracy = len(found_keywords) / len(test['expected_keywords']) if test['expected_keywords'] else 0
            
            print(f"    返回 {len(returned_texts)} 条结果")
            if returned_texts:
                print(f"    结果: {returned_texts[:2]}")
            print(f"    找到关键词: {found_keywords}/{test['expected_keywords']}")
            print(f"    准确率: {accuracy:.0%}")
            
            results.append({
                "query": test['query'],
                "description": test['description'],
                "accuracy": accuracy,
                "found": found_keywords,
                "expected": test['expected_keywords']
            })
        else:
            print(f"    ❌ 无结果")
            results.append({
                "query": test['query'],
                "description": test['description'],
                "accuracy": 0,
                "found": [],
                "expected": test['expected_keywords']
            })
    
    # 计算平均准确率
    avg_accuracy = sum(r['accuracy'] for r in results) / len(results) if results else 0
    print(f"\n  📊 平均准确率: {avg_accuracy:.0%}")
    
    return results, avg_accuracy


def print_comparison(v1_results, v1_avg, v2_results, v2_avg):
    """打印对比结果"""
    print("\n" + "="*80)
    print("对比结果")
    print("="*80)
    
    print(f"\nV1（使用代词解析）: {v1_avg:.0%}")
    print(f"V2（不使用代词解析）: {v2_avg:.0%}")
    
    improvement = ((v1_avg - v2_avg) / v2_avg * 100) if v2_avg > 0 else 0
    if v2_avg == 0 and v1_avg > 0:
        improvement_desc = "从 0 提升到 " + f"{v1_avg:.0%}"
    else:
        improvement_desc = f"{improvement:+.1f}%"
    
    print(f"提升: {improvement_desc}")
    
    print(f"\n{'测试项':<20} {'V1':<10} {'V2':<10} {'差异':<10}")
    print("-" * 60)
    
    for v1_r, v2_r in zip(v1_results, v2_results):
        diff = v1_r['accuracy'] - v2_r['accuracy']
        print(f"{v1_r['description']:<18} {v1_r['accuracy']:<10.0%} {v2_r['accuracy']:<10.0%} {diff:+.0%}")


def main():
    """运行对比实验"""
    print("\n" + "🚀" * 40)
    print("代词解析对检索正确率的影响测试")
    print("🚀" * 40)
    
    # 实验 1: V2（不使用代词解析）
    if not add_memories_v2():
        print("❌ 实验 1 失败，退出")
        return
    
    time.sleep(2)  # 等待索引更新
    v2_results, v2_avg = test_retrieval_with_v2("pronoun_v2", "V2（无代词解析）")
    
    # 实验 2: V1（使用代词解析）
    if not add_memories_v1():
        print("❌ 实验 2 失败，退出")
        return
    
    time.sleep(2)  # 等待索引更新
    v1_results, v1_avg = test_retrieval_with_v1("pronoun_v1", "V1（有代词解析）")
    
    # 对比结果
    print_comparison(v1_results, v1_avg, v2_results, v2_avg)
    
    # 结论
    print("\n" + "="*80)
    print("结论")
    print("="*80)
    
    improvement = v1_avg - v2_avg
    if improvement > 0.1:
        print(f"✅ 代词解析显著提升检索正确率（+{improvement:.0%}）")
        print("   建议：V2 应该添加代词解析")
    elif improvement > 0.05:
        print(f"⚠️  代词解析有一定提升（+{improvement:.0%}）")
        print("   建议：可以考虑添加代词解析")
    else:
        print(f"ℹ️  代词解析提升不明显（+{improvement:.0%}）")
        print("   建议：优先级较低")


if __name__ == "__main__":
    main()

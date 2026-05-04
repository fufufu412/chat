"""
测试代词解析对检索正确率的影响

实验设计：
1. 添加带代词的记忆（不使用代词解析）
2. 测试检索效果
3. 清空数据
4. 添加带代词的记忆（使用代词解析）
5. 测试检索效果
6. 对比结果
"""
import requests
import json
import time

BASE_URL = "http://localhost:8080"

# 测试数据：包含代词的记忆
TEST_MEMORIES = [
    {"user_id": "pronoun_test", "content": "我是张三，住在深圳"},  # 建立身份
    {"user_id": "pronoun_test", "content": "我昨天去了北京出差"},  # 代词"我"
    {"user_id": "pronoun_test", "content": "我的朋友李四是医生"},  # 朋友关系
    {"user_id": "pronoun_test", "content": "我喜欢打篮球和游泳"},  # 爱好
    {"user_id": "pronoun_test", "content": "我的工作是在腾讯做软件工程师"},  # 工作
]

# 测试查询
TEST_QUERIES = [
    {
        "query": "张三的工作是什么",
        "expected": ["腾讯", "软件工程师"],
        "description": "查询工作信息"
    },
    {
        "query": "张三住在哪里",
        "expected": ["深圳"],
        "description": "查询住址"
    },
    {
        "query": "张三的爱好",
        "expected": ["篮球", "游泳"],
        "description": "查询爱好"
    },
    {
        "query": "张三去了哪里",
        "expected": ["北京"],
        "description": "查询行程"
    },
    {
        "query": "张三的朋友",
        "expected": ["李四", "医生"],
        "description": "查询朋友"
    },
]


def clear_memories(user_id):
    """清空指定用户的所有记忆"""
    print(f"\n🧹 清空 {user_id} 的记忆...")
    
    # 使用 V2 接口搜索
    resp = requests.post(
        f"{BASE_URL}/api/v2/memory/search",
        json={
            "user_id": user_id,
            "query": "",
            "limit": 100
        }
    )
    
    if resp.status_code == 200:
        memories = resp.json().get('results', [])
        print(f"  找到 {len(memories)} 条记忆")
        
        # 删除每条记忆
        for mem in memories:
            mem_id = mem.get('id')
            if mem_id:
                del_resp = requests.delete(f"{BASE_URL}/api/v2/memory/{mem_id}")
                if del_resp.status_code == 200:
                    print(f"  ✅ 删除 {mem_id[:8]}...")
                else:
                    print(f"  ⚠️  删除失败: {del_resp.status_code}")
    else:
        print(f"  ⚠️  查询失败: {resp.status_code}")


def add_memories_without_pronoun_resolution():
    """添加记忆（不使用代词解析）"""
    print("\n" + "="*80)
    print("实验 1: 不使用代词解析")
    print("="*80)
    
    clear_memories("pronoun_test")
    
    # 使用 V2 批量添加（当前没有代词解析）
    print(f"\n📤 添加 {len(TEST_MEMORIES)} 条记忆...")
    response = requests.post(
        f"{BASE_URL}/api/v2/memory/add-batch",
        json={"memories": TEST_MEMORIES},
        timeout=120
    )
    
    if response.status_code == 200:
        data = response.json()
        print(f"✅ 成功添加 {data.get('success_count', 0)}/{data.get('total', 0)} 条记忆")
        return True
    else:
        print(f"❌ 添加失败: {response.status_code}")
        return False


def add_memories_with_pronoun_resolution():
    """添加记忆（使用代词解析）"""
    print("\n" + "="*80)
    print("实验 2: 使用代词解析（V1）")
    print("="*80)
    
    clear_memories("pronoun_test_v1")
    
    # 使用 V1 批量添加（有代词解析）
    memories_v1 = [
        {**mem, "user_id": "pronoun_test_v1"}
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
        print(f"✅ 成功添加 {data.get('success_count', 0)}/{data.get('total', 0)} 条记忆")
        return True
    else:
        print(f"❌ 添加失败: {response.status_code}")
        return False


def test_retrieval(user_id, experiment_name):
    """测试检索效果"""
    print(f"\n🔍 测试 {experiment_name} 的检索效果...")
    
    results = []
    
    for i, test in enumerate(TEST_QUERIES, 1):
        print(f"\n  测试 {i}: {test['description']}")
        print(f"    查询: '{test['query']}'")
        print(f"    期望: {test['expected']}")
        
        # 搜索
        response = requests.post(
            f"{BASE_URL}/api/v2/memory/search",
            json={
                "user_id": user_id,
                "query": test["query"],
                "limit": 3
            },
            timeout=30
        )
        
        if response.status_code == 200:
            data = response.json()
            memories = data.get('results', [])
            
            # 提取返回的记忆内容
            returned_texts = [m.get('content', '') for m in memories]
            
            # 检查是否包含期望的关键词
            found_keywords = []
            for keyword in test['expected']:
                for text in returned_texts:
                    if keyword in text:
                        found_keywords.append(keyword)
                        break
            
            # 计算准确率
            accuracy = len(found_keywords) / len(test['expected']) if test['expected'] else 0
            
            print(f"    返回 {len(memories)} 条结果")
            print(f"    找到关键词: {found_keywords}/{test['expected']}")
            print(f"    准确率: {accuracy:.0%}")
            
            results.append({
                "query": test['query'],
                "description": test['description'],
                "accuracy": accuracy,
                "found": found_keywords,
                "expected": test['expected']
            })
        else:
            print(f"    ❌ 搜索失败: {response.status_code}")
            results.append({
                "query": test['query'],
                "description": test['description'],
                "accuracy": 0,
                "found": [],
                "expected": test['expected']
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
    print(f"提升: {improvement:+.1f}%")
    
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
    if not add_memories_without_pronoun_resolution():
        print("❌ 实验 1 失败，退出")
        return
    
    time.sleep(2)  # 等待索引更新
    v2_results, v2_avg = test_retrieval("pronoun_test", "V2（无代词解析）")
    
    # 实验 2: V1（使用代词解析）
    if not add_memories_with_pronoun_resolution():
        print("❌ 实验 2 失败，退出")
        return
    
    time.sleep(2)  # 等待索引更新
    v1_results, v1_avg = test_retrieval("pronoun_test_v1", "V1（有代词解析）")
    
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

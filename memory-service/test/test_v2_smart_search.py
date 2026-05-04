"""
测试 V2 智能搜索功能
"""
import requests
import json
import time

BASE_URL = "http://localhost:8080"

def test_smart_search():
    """测试智能搜索"""
    print("\n" + "="*80)
    print("测试 1: 智能搜索 - 语义查询")
    print("="*80)
    
    query = "张三的工作是什么"
    print(f"\n🔍 查询: '{query}'")
    
    response = requests.post(
        f"{BASE_URL}/api/v2/memory/search",
        json={
            "user_id": "pronoun_v2",
            "query": query,
            "limit": 3,
            "enable_fusion": True,
            "enable_smart_search": True
        },
        timeout=30
    )
    
    if response.status_code == 200:
        data = response.json()
        print(f"✅ 成功")
        print(f"📊 完整响应: {json.dumps(data, indent=2, ensure_ascii=False)[:500]}")
        
        if data.get('results'):
            print(f"\n📝 搜索结果:")
            for i, result in enumerate(data['results'][:2], 1):
                print(f"  {i}. {result.get('text', 'N/A')}")
                print(f"     分数: {result.get('score', 0):.3f}")
    else:
        print(f"❌ 失败: {response.status_code}")


def test_multi_hop_search():
    """测试多跳查询"""
    print("\n" + "="*80)
    print("测试 2: 智能搜索 - 多跳查询")
    print("="*80)
    
    query = "张三的朋友是谁"
    print(f"\n🔍 查询: '{query}'")
    
    response = requests.post(
        f"{BASE_URL}/api/v2/memory/search",
        json={
            "user_id": "pronoun_v2",
            "query": query,
            "limit": 3,
            "enable_fusion": True,
            "enable_smart_search": True
        },
        timeout=30
    )
    
    if response.status_code == 200:
        data = response.json()
        print(f"✅ 成功")
        print(f"📊 意图: {data.get('intent', {}).get('intent_type', 'N/A')}")
        print(f"📊 结果数: {data.get('total', 0)}")
        print(f"📊 多跳路径: {data.get('multi_hop_total', 0)}")
        
        if data.get('intent'):
            intent = data['intent']
            print(f"   - 类型: {intent.get('intent_type')}")
            print(f"   - 源实体: {intent.get('source_entity')}")
            print(f"   - 目标实体: {intent.get('target_entity')}")
            print(f"   - 跳数: {intent.get('hops')}")
            print(f"   - 置信度: {intent.get('confidence', 0):.2f}")
            print(f"   - 推理: {intent.get('reasoning', '')}")
        
        if data.get('multi_hop_paths'):
            print(f"\n🔗 多跳路径:")
            for i, path in enumerate(data['multi_hop_paths'][:2], 1):
                print(f"  {i}. {' → '.join(path.get('entities', []))}")
                print(f"     长度: {path.get('length')} 跳")
        
        if data.get('results'):
            print(f"\n📝 语义搜索结果:")
            for i, result in enumerate(data['results'][:2], 1):
                print(f"  {i}. {result.get('text', 'N/A')}")
                print(f"     分数: {result.get('score', 0):.3f}")
    else:
        print(f"❌ 失败: {response.status_code}")


def test_disable_smart_search():
    """测试禁用智能搜索"""
    print("\n" + "="*80)
    print("测试 3: 禁用智能搜索")
    print("="*80)
    
    query = "张三的工作"
    print(f"\n🔍 查询: '{query}' (禁用智能搜索)")
    
    response = requests.post(
        f"{BASE_URL}/api/v2/memory/search",
        json={
            "user_id": "pronoun_v2",
            "query": query,
            "limit": 3,
            "enable_fusion": True,
            "enable_smart_search": False
        },
        timeout=30
    )
    
    if response.status_code == 200:
        data = response.json()
        print(f"✅ 成功")
        print(f"📊 意图: {data.get('intent', 'None')}")
        print(f"📊 结果数: {data.get('total', 0)}")
        print(f"📊 多跳路径: {data.get('multi_hop_total', 0)}")
        
        if data.get('results'):
            print(f"\n📝 搜索结果:")
            for i, result in enumerate(data['results'][:2], 1):
                print(f"  {i}. {result.get('text', 'N/A')}")
                print(f"     分数: {result.get('score', 0):.3f}")
    else:
        print(f"❌ 失败: {response.status_code}")


def main():
    """运行所有测试"""
    print("\n" + "🚀" * 40)
    print("V2 智能搜索功能测试")
    print("🚀" * 40)
    
    # 测试 1: 语义查询
    try:
        test_smart_search()
    except Exception as e:
        print(f"❌ 测试失败: {e}")
    
    # 测试 2: 多跳查询
    try:
        test_multi_hop_search()
    except Exception as e:
        print(f"❌ 测试失败: {e}")
    
    # 测试 3: 禁用智能搜索
    try:
        test_disable_smart_search()
    except Exception as e:
        print(f"❌ 测试失败: {e}")
    
    print("\n" + "="*80)
    print("测试完成")
    print("="*80)


if __name__ == "__main__":
    main()

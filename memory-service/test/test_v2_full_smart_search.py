"""
V2 智能搜索完整测试（清空数据库后）
"""
import requests
import json
import time

BASE_URL = "http://localhost:8080"

def add_test_data():
    """添加测试数据"""
    print("\n" + "="*80)
    print("步骤 1: 添加测试数据")
    print("="*80)
    
    # 使用 V2 批量添加
    memories = [
        {"user_id": "test_v2", "content": "我是张三，住在深圳"},
        {"user_id": "test_v2", "content": "我昨天去了北京出差"},
        {"user_id": "test_v2", "content": "我的朋友李四是医生"},
        {"user_id": "test_v2", "content": "我喜欢打篮球和游泳"},
        {"user_id": "test_v2", "content": "我的工作是在腾讯做软件工程师"},
    ]
    
    print(f"\n📤 添加 {len(memories)} 条记忆...")
    
    response = requests.post(
        f"{BASE_URL}/api/v2/memory/add-batch",
        json={"memories": memories},
        timeout=60
    )
    
    if response.status_code == 200:
        data = response.json()
        print(f"✅ 添加成功: {data.get('success_count', 0)}/{data.get('total', 0)}")
        return True
    else:
        print(f"❌ 添加失败: {response.status_code}")
        print(f"   响应: {response.text}")
        return False


def test_semantic_search():
    """测试语义搜索"""
    print("\n" + "="*80)
    print("步骤 2: 测试语义搜索")
    print("="*80)
    
    query = "张三的工作是什么"
    print(f"\n🔍 查询: '{query}'")
    
    response = requests.post(
        f"{BASE_URL}/api/v2/memory/search",
        json={
            "user_id": "test_v2",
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
        print(f"📊 意图类型: {data.get('intent', {}).get('intent_type', 'N/A')}")
        print(f"📊 置信度: {data.get('intent', {}).get('confidence', 0):.2f}")
        print(f"📊 结果数: {data.get('total', 0)}")
        print(f"📊 多跳路径: {data.get('multi_hop_total', 0)}")
        
        if data.get('intent'):
            intent = data['intent']
            print(f"\n💡 意图推理:")
            print(f"   {intent.get('reasoning', '')}")
        
        if data.get('results'):
            print(f"\n📝 搜索结果:")
            for i, result in enumerate(data['results'][:3], 1):
                print(f"  {i}. {result.get('text', 'N/A')}")
                print(f"     分数: {result.get('score', 0):.3f}")
    else:
        print(f"❌ 失败: {response.status_code}")


def test_multi_hop_search():
    """测试多跳搜索"""
    print("\n" + "="*80)
    print("步骤 3: 测试多跳搜索")
    print("="*80)
    
    query = "张三的朋友是谁"
    print(f"\n🔍 查询: '{query}'")
    
    response = requests.post(
        f"{BASE_URL}/api/v2/memory/search",
        json={
            "user_id": "test_v2",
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
        print(f"📊 意图类型: {data.get('intent', {}).get('intent_type', 'N/A')}")
        print(f"📊 源实体: {data.get('intent', {}).get('source_entity', 'N/A')}")
        print(f"📊 目标实体: {data.get('intent', {}).get('target_entity', 'N/A')}")
        print(f"📊 跳数: {data.get('intent', {}).get('hops', 0)}")
        print(f"📊 置信度: {data.get('intent', {}).get('confidence', 0):.2f}")
        print(f"📊 语义结果: {data.get('total', 0)} 条")
        print(f"📊 多跳路径: {data.get('multi_hop_total', 0)} 条")
        
        if data.get('intent'):
            intent = data['intent']
            print(f"\n💡 意图推理:")
            print(f"   {intent.get('reasoning', '')}")
        
        if data.get('multi_hop_paths'):
            print(f"\n🔗 多跳路径:")
            for i, path in enumerate(data['multi_hop_paths'][:3], 1):
                print(f"  {i}. {' → '.join(path.get('entities', []))}")
                print(f"     长度: {path.get('length')} 跳")
                print(f"     关系: {', '.join(path.get('relationships', []))}")
        
        if data.get('results'):
            print(f"\n📝 语义搜索结果:")
            for i, result in enumerate(data['results'][:2], 1):
                print(f"  {i}. {result.get('text', 'N/A')}")
                print(f"     分数: {result.get('score', 0):.3f}")
    else:
        print(f"❌ 失败: {response.status_code}")


def test_complex_multi_hop():
    """测试复杂多跳查询"""
    print("\n" + "="*80)
    print("步骤 4: 测试复杂多跳查询")
    print("="*80)
    
    query = "张三怎么认识李四"
    print(f"\n🔍 查询: '{query}'")
    
    response = requests.post(
        f"{BASE_URL}/api/v2/memory/search",
        json={
            "user_id": "test_v2",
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
        print(f"📊 意图类型: {data.get('intent', {}).get('intent_type', 'N/A')}")
        print(f"📊 源实体: {data.get('intent', {}).get('source_entity', 'N/A')}")
        print(f"📊 目标实体: {data.get('intent', {}).get('target_entity', 'N/A')}")
        print(f"📊 语义结果: {data.get('total', 0)} 条")
        print(f"📊 多跳路径: {data.get('multi_hop_total', 0)} 条")
        
        if data.get('multi_hop_paths'):
            print(f"\n🔗 多跳路径:")
            for i, path in enumerate(data['multi_hop_paths'][:3], 1):
                print(f"  {i}. {' → '.join(path.get('entities', []))}")
                print(f"     关系: {', '.join(path.get('relationships', []))}")
    else:
        print(f"❌ 失败: {response.status_code}")


def test_disable_smart_search():
    """测试禁用智能搜索"""
    print("\n" + "="*80)
    print("步骤 5: 测试禁用智能搜索")
    print("="*80)
    
    query = "张三的工作"
    print(f"\n🔍 查询: '{query}' (禁用智能搜索)")
    
    response = requests.post(
        f"{BASE_URL}/api/v2/memory/search",
        json={
            "user_id": "test_v2",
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
        print(f"📊 意图: {data.get('intent', {}).get('intent_type', 'N/A')}")
        print(f"📊 结果数: {data.get('total', 0)}")
        
        if data.get('results'):
            print(f"\n📝 搜索结果:")
            for i, result in enumerate(data['results'][:2], 1):
                print(f"  {i}. {result.get('text', 'N/A')}")
                print(f"     分数: {result.get('score', 0):.3f}")
    else:
        print(f"❌ 失败: {response.status_code}")


def main():
    """运行完整测试流程"""
    print("\n" + "🚀" * 40)
    print("V2 智能搜索完整测试")
    print("🚀" * 40)
    
    # 步骤 1: 添加测试数据
    if not add_test_data():
        print("\n❌ 添加测试数据失败，终止测试")
        return
    
    # 等待数据索引
    print("\n⏳ 等待数据索引...")
    time.sleep(2)
    
    # 步骤 2-5: 各种搜索测试
    try:
        test_semantic_search()
    except Exception as e:
        print(f"❌ 测试失败: {e}")
        import traceback
        traceback.print_exc()
    
    try:
        test_multi_hop_search()
    except Exception as e:
        print(f"❌ 测试失败: {e}")
        import traceback
        traceback.print_exc()
    
    try:
        test_complex_multi_hop()
    except Exception as e:
        print(f"❌ 测试失败: {e}")
        import traceback
        traceback.print_exc()
    
    try:
        test_disable_smart_search()
    except Exception as e:
        print(f"❌ 测试失败: {e}")
        import traceback
        traceback.print_exc()
    
    print("\n" + "="*80)
    print("✅ 测试完成")
    print("="*80)


if __name__ == "__main__":
    main()

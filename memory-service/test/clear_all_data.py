"""清空所有数据库数据（Neo4j + Qdrant + Redis）"""
import requests
import json

BASE_URL = "http://localhost:8080"

def clear_all_data():
    """删除所有记忆、实体和向量数据"""
    
    print("="*80)
    print("清空所有数据库数据")
    print("="*80)
    
    # 使用 V1 的 delete_all 端点
    print("\n🗑️  调用 /api/v1/memory/all 删除所有数据...")
    
    try:
        response = requests.delete(
            f"{BASE_URL}/api/v1/memory/all",
            timeout=30
        )
        
        if response.status_code == 200:
            data = response.json()
            print(f"✅ 删除成功!")
            print(f"   - 删除记忆: {data.get('deleted_memories', 0)} 条")
            print(f"   - 删除实体: {data.get('deleted_entities', 0)} 个")
            print(f"   - 删除向量: {data.get('deleted_vectors', 0)} 个")
            print(f"   - 删除Redis键: {data.get('deleted_redis_keys', 0)} 个")
        else:
            print(f"❌ 删除失败: {response.status_code}")
            print(f"   响应: {response.text}")
            
    except Exception as e:
        print(f"❌ 请求失败: {e}")
    
    # 验证清空结果
    print("\n🔍 验证清空结果...")
    
    # 检查 V1 搜索
    try:
        response = requests.post(
            f"{BASE_URL}/api/v1/memory/search",
            json={
                "user_id": "test_user",
                "query": "测试",
                "limit": 10
            },
            timeout=30
        )
        
        if response.status_code == 200:
            data = response.json()
            v1_count = data.get('total', 0)
            print(f"   V1 搜索结果: {v1_count} 条")
        else:
            print(f"   V1 搜索失败: {response.status_code}")
    except Exception as e:
        print(f"   V1 搜索错误: {e}")
    
    # 检查 V2 搜索
    try:
        response = requests.post(
            f"{BASE_URL}/api/v2/memory/search",
            json={
                "user_id": "test_user",
                "query": "测试",
                "limit": 10,
                "enable_smart_search": False
            },
            timeout=30
        )
        
        if response.status_code == 200:
            data = response.json()
            v2_count = data.get('total', 0)
            print(f"   V2 搜索结果: {v2_count} 条")
        else:
            print(f"   V2 搜索失败: {response.status_code}")
    except Exception as e:
        print(f"   V2 搜索错误: {e}")
    
    print("\n" + "="*80)
    print("清空完成!")
    print("="*80)


if __name__ == "__main__":
    clear_all_data()

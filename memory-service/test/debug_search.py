"""
检查实际检索结果
"""
import requests
import json

BASE_URL = "http://localhost:8080"

def check_results():
    """检查两个用户的检索结果"""
    
    for user_id in ["pronoun_test", "pronoun_test_v1"]:
        print(f"\n{'='*80}")
        print(f"用户: {user_id}")
        print(f"{'='*80}")
        
        # 搜索所有记忆
        resp = requests.post(
            f"{BASE_URL}/api/v2/memory/search",
            json={
                "user_id": user_id,
                "query": "",
                "limit": 10
            }
        )
        
        if resp.status_code == 200:
            data = resp.json()
            memories = data.get('results', [])
            print(f"\n找到 {len(memories)} 条记忆:\n")
            
            for i, mem in enumerate(memories, 1):
                print(f"{i}. {mem.get('content', 'N/A')}")
                print(f"   Score: {mem.get('score', 'N/A')}")
                print()
        else:
            print(f"搜索失败: {resp.status_code}")
        
        # 测试具体查询
        print(f"\n测试查询 '张三的工作':")
        resp = requests.post(
            f"{BASE_URL}/api/v2/memory/search",
            json={
                "user_id": user_id,
                "query": "张三的工作是什么",
                "limit": 3
            }
        )
        
        if resp.status_code == 200:
            data = resp.json()
            memories = data.get('results', [])
            print(f"返回 {len(memories)} 条结果:\n")
            
            for i, mem in enumerate(memories, 1):
                print(f"{i}. {mem.get('content', 'N/A')}")
                print(f"   Score: {mem.get('score', 'N/A')}")
                print()
        else:
            print(f"搜索失败: {resp.status_code}")


if __name__ == "__main__":
    check_results()

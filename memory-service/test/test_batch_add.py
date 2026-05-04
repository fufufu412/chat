"""
Test batch memory addition endpoint - moljok & yuzuki conversation scenario
"""
import requests
import time
from datetime import datetime

BASE_URL = "http://localhost:8000/api/v1"


def test_moljok_yuzuki_conversation():
    """Test batch adding with moljok and yuzuki conversation scenario"""
    
    print("\n" + "=" * 80)
    print("测试: moljok 与 yuzuki 对话场景批量添加（5条记忆）")
    print("=" * 80)
    
    # Real conversation scenario: 5 memories from their dialogue
    batch_request = {
        "memories": [
            # moljok's memories
            {
                "user_id": "moljok",
                "content": "moljok 是一名软件工程师，专注于 AI 和机器学习领域",
                "observation_date": "2026-04-19T10:00:00"
            },
            {
                "user_id": "moljok",
                "content": "moljok 正在开发一个记忆管理系统，使用 Neo4j 图谱和 Qdrant 向量数据库"
            },
            
            # yuzuki's memories
            {
                "user_id": "yuzuki",
                "content": "yuzuki 是 moljok 的朋友，对技术也很感兴趣"
            },
            {
                "user_id": "yuzuki",
                "content": "yuzuki 昨天和 moljok 讨论了 GraphRAG 技术的应用场景"
            },
            
            # Relationship memory
            {
                "user_id": "moljok",
                "content": "moljok 和 yuzuki 经常一起讨论技术问题，每周都会交流"
            }
        ]
    }
    
    print(f"\n发送批量请求: {len(batch_request['memories'])} 条记忆")
    print(f"涉及用户: moljok, yuzuki")
    print(f"处理模式: 批处理 (一次 LLM 调用)")
    
    # Send batch request
    start_time = time.time()
    
    response = requests.post(
        f"{BASE_URL}/memory/add-batch",
        json=batch_request,
        timeout=300  # 5 minutes
    )
    
    elapsed = time.time() - start_time
    
    if response.status_code == 200:
        result = response.json()
        
        print(f"\n✅ 批量添加完成!")
        print(f"   总数: {result['total']}")
        print(f"   成功: {result['success_count']}")
        print(f"   失败: {result['failed_count']}")
        print(f"   整体成功: {result['success']}")
        print(f"   总耗时: {elapsed:.2f}s")
        print(f"   平均每条: {elapsed/len(batch_request['memories']):.2f}s")
        
        print(f"\n详细结果:")
        for item in result['results']:
            status = "✅" if item['success'] else "❌"
            print(f"   [{item['index']}] {status} user={item['user_id']}", end="")
            if item['memory_id']:
                print(f" → {item['memory_id'][:8]}...")
            else:
                print(f" → {item['message']}")
        
        # Verify by searching each user
        print(f"\n" + "=" * 80)
        print("验证: 查询 moljok 和 yuzuki 的记忆")
        print("=" * 80)
        
        for user_id in ["moljok", "yuzuki"]:
            resp = requests.post(
                f"{BASE_URL}/memory/search",
                json={
                    "user_id": user_id,
                    "query": "技术",  # Search for tech-related memories
                    "limit": 10,
                    "current_only": False
                }
            )
            
            if resp.status_code == 200:
                memories = resp.json().get('results', [])
                print(f"\n{user_id}: {len(memories)} 条记忆")
                for i, mem in enumerate(memories, 1):
                    print(f"   {i}. {mem['text']}")
                    if mem.get('valid_from'):
                        print(f"      时间: {mem['valid_from'][:10]}")
    else:
        print(f"\n❌ 请求失败: {response.status_code}")
        print(f"   {response.text}")


if __name__ == "__main__":
    try:
        test_moljok_yuzuki_conversation()
        
        print("\n" + "=" * 80)
        print("测试完成!")
        print("=" * 80)
        
    except requests.exceptions.ConnectionError:
        print("❌ 无法连接到服务，请先启动 memory-service:")
        print("   cd memory-service")
        print("   python -m uvicorn main:app --host 0.0.0.0 --port 8000")
    except Exception as e:
        print(f"❌ 测试失败: {e}")
        import traceback
        traceback.print_exc()

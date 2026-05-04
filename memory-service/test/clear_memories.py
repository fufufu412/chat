"""Clear all memories for moljok and yuzuki"""
import requests

BASE_URL = "http://localhost:8000/api/v1"

def clear_all_memories():
    """Delete all memories for specific users"""
    
    for user_id in ["moljok", "yuzuki"]:
        print(f"\n清空 {user_id} 的所有记忆...")
        
        # Search all memories
        resp = requests.post(
            f"{BASE_URL}/memory/search",
            json={
                "user_id": user_id,
                "query": "",
                "limit": 100
            }
        )
        
        if resp.status_code == 200:
            memories = resp.json().get('results', [])
            print(f"  找到 {len(memories)} 条记忆")
            
            # Delete each memory
            for mem in memories:
                mem_id = mem.get('id')
                if mem_id:
                    del_resp = requests.delete(f"{BASE_URL}/memory/{mem_id}")
                    if del_resp.status_code == 200:
                        print(f"  ✅ 删除 {mem_id[:8]}...")
                    else:
                        print(f"  ❌ 删除失败: {del_resp.status_code}")
        else:
            print(f"  ❌ 查询失败: {resp.status_code}")

if __name__ == "__main__":
    clear_all_memories()
    print("\n✅ 清空完成!")

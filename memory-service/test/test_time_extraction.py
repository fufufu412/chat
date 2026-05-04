"""
Test time extraction from memory content

This script tests:
1. LLM-based time extraction
2. Memory creation with extracted time
3. Time-point queries to verify correct temporal behavior
"""
import requests
import json
from datetime import datetime

BASE_URL = "http://localhost:8000/api/v1"

def test_time_extraction():
    """Test that time is extracted from memory content"""
    
    print("=" * 80)
    print("测试: 从记忆内容中提取时间信息")
    print("=" * 80)
    
    user_id = "time_test_user"
    
    # Test cases with different time expressions
    test_cases = [
        {
            "content": "摩尔上个月去了北京出差",
            "expected_time": "上个月",
            "description": "相对时间 - 上个月"
        },
        {
            "content": "张三在2025年12月参加了编程比赛",
            "expected_time": "2025年12月",
            "description": "绝对时间 - 2025年12月"
        },
        {
            "content": "李四昨天买了一台新电脑",
            "expected_time": "昨天",
            "description": "相对时间 - 昨天"
        },
        {
            "content": "小红是一名软件工程师",
            "expected_time": None,
            "description": "无时间信息 - 当前状态"
        },
        {
            "content": "摩尔去年开始学习机器学习",
            "expected_time": "去年",
            "description": "相对时间 - 去年"
        },
    ]
    
    print(f"\n添加 {len(test_cases)} 条包含不同时间表达式的记忆...\n")
    
    for i, case in enumerate(test_cases, 1):
        print(f"[{i}] {case['description']}")
        print(f"    内容: {case['content']}")
        
        # Add memory
        response = requests.post(
            f"{BASE_URL}/memory/add",
            json={
                "user_id": user_id,
                "content": case["content"],
            }
        )
        
        if response.status_code == 200:
            result = response.json()
            print(f"    ✅ 添加成功: {result['memory_id'][:8]}...")
        else:
            print(f"    ❌ 添加失败: {response.text}")
        print()
    
    # Wait a moment for processing
    import time
    time.sleep(1)
    
    print("\n" + "=" * 80)
    print("查询1: 查询'上个月'的记忆")
    print("=" * 80)
    
    response = requests.post(
        f"{BASE_URL}/memory/search/smart-as_of",
        json={
            "user_id": user_id,
            "time_expression": "上个月",
        }
    )
    
    if response.status_code == 200:
        result = response.json()
        print(f"\n📅 时间点: {result['time_intent']['parsed_datetime']}")
        print(f"📝 找到 {result['total']} 条记忆:\n")
        
        for i, mem in enumerate(result['results'], 1):
            print(f"   #{i} [{mem.get('valid_from', 'N/A')[:10]}] {mem['text']}")
    else:
        print(f"❌ 查询失败: {response.text}")
    
    print("\n" + "=" * 80)
    print("查询2: 查询'现在'的记忆")
    print("=" * 80)
    
    response = requests.post(
        f"{BASE_URL}/memory/search/smart-as_of",
        json={
            "user_id": user_id,
            "time_expression": "现在",
        }
    )
    
    if response.status_code == 200:
        result = response.json()
        print(f"\n📅 时间点: {result['time_intent']['parsed_datetime']}")
        print(f"📝 找到 {result['total']} 条记忆:\n")
        
        for i, mem in enumerate(result['results'], 1):
            print(f"   #{i} [{mem.get('valid_from', 'N/A')[:10]}] {mem['text']}")
    else:
        print(f"❌ 查询失败: {response.text}")
    
    print("\n" + "=" * 80)
    print("查询3: 查询'去年'的记忆")
    print("=" * 80)
    
    response = requests.post(
        f"{BASE_URL}/memory/search/smart-as_of",
        json={
            "user_id": user_id,
            "time_expression": "去年",
        }
    )
    
    if response.status_code == 200:
        result = response.json()
        print(f"\n📅 时间点: {result['time_intent']['parsed_datetime']}")
        print(f"📝 找到 {result['total']} 条记忆:\n")
        
        for i, mem in enumerate(result['results'], 1):
            print(f"   #{i} [{mem.get('valid_from', 'N/A')[:10]}] {mem['text']}")
    else:
        print(f"❌ 查询失败: {response.text}")
    
    print("\n" + "=" * 80)
    print("测试完成!")
    print("=" * 80)


def test_explicit_observation_date():
    """Test explicit observation_date parameter"""
    
    print("\n" + "=" * 80)
    print("测试: 使用显式 observation_date 参数")
    print("=" * 80)
    
    user_id = "explicit_time_user"
    
    # Add memory with explicit date
    explicit_date = "2025-06-15T10:00:00"
    content = "摩尔参加了人工智能大会"
    
    print(f"\n添加记忆:")
    print(f"  内容: {content}")
    print(f"  观察时间: {explicit_date}")
    
    response = requests.post(
        f"{BASE_URL}/memory/add",
        json={
            "user_id": user_id,
            "content": content,
            "observation_date": explicit_date,
        }
    )
    
    if response.status_code == 200:
        result = response.json()
        print(f"  ✅ 添加成功: {result['memory_id'][:8]}...")
    else:
        print(f"  ❌ 添加失败: {response.text}")
        return
    
    # Query at the explicit time
    import time
    time.sleep(1)
    
    print(f"\n查询时间点: {explicit_date}")
    response = requests.post(
        f"{BASE_URL}/memory/search/as_of",
        params={  # 使用查询参数，不是 JSON body
            "user_id": user_id,
            "as_of": explicit_date,
        }
    )
    
    if response.status_code == 200:
        result = response.json()
        print(f"📝 找到 {len(result['results'])} 条记忆:\n")
        
        for i, mem in enumerate(result['results'], 1):
            print(f"   #{i} [{mem.get('valid_from', 'N/A')}] {mem['text']}")
    else:
        print(f"❌ 查询失败: {response.text}")


if __name__ == "__main__":
    try:
        test_time_extraction()
        test_explicit_observation_date()
    except requests.exceptions.ConnectionError:
        print("❌ 无法连接到服务，请先启动 memory-service:")
        print("   cd memory-service")
        print("   python main.py")
    except Exception as e:
        print(f"❌ 测试失败: {e}")
        import traceback
        traceback.print_exc()

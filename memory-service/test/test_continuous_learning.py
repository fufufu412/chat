"""
测试持续学习系统

验证：
1. 错误收集器工作正常
2. 模型训练器可以训练
3. 监控 API 可用
"""
import requests
import json
import sys

if sys.platform == 'win32':
    import io
    sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8')
    sys.stderr = io.TextIOWrapper(sys.stderr.buffer, encoding='utf-8')

BASE_URL = "http://localhost:8080"

def test_error_collector():
    """测试错误收集器"""
    print("="*70)
    print("测试 1: 错误收集器")
    print("="*70)
    
    # 发送一些会导致低置信度的查询
    test_queries = [
        "测试查询1",  # 无意义查询，置信度应该很低
        "abcdefg",    # 英文字母，应该触发 fallback
        "123456",     # 纯数字，应该触发 fallback
    ]
    
    for query in test_queries:
        r = requests.post(
            f"{BASE_URL}/api/v2/memory/search",
            json={
                "user_id": "test_user",
                "query": query,
                "limit": 3,
                "enable_smart_search": True
            },
            timeout=10
        )
        
        if r.status_code == 200:
            data = r.json()
            intent = data.get('intent', {})
            print(f"  查询: '{query}'")
            print(f"    意图: {intent.get('intent_type')}")
            print(f"    置信度: {intent.get('confidence', 0):.2f}")
            print(f"    推理: {intent.get('reasoning', '')[:50]}")
        else:
            print(f"  查询: '{query}' - 失败: {r.status_code}")
    
    print()


def test_monitoring_api():
    """测试监控 API"""
    print("="*70)
    print("测试 2: 监控 API")
    print("="*70)
    
    # 1. 查看系统状态
    print("\n📊 系统状态:")
    r = requests.get(f"{BASE_URL}/api/v1/learning/status", timeout=5)
    if r.status_code == 200:
        data = r.json()
        status = data.get('status', {})
        
        print(f"  ✅ 系统状态获取成功")
        
        # 模型信息
        model_info = status.get('model_info', {})
        if model_info.get('exists'):
            print(f"  📦 模型: {model_info.get('path')}")
            print(f"  📏 大小: {model_info.get('size_mb', 0):.2f} MB")
            print(f"  🕒 更新时间: {model_info.get('last_modified')}")
        
        # 错误统计
        error_stats = status.get('error_stats', {})
        print(f"  ❌ 错误数: {error_stats.get('total_errors', 0)}")
        
        # 调度器
        scheduler = status.get('scheduler', {})
        print(f"  ⏰ 下次训练: {scheduler.get('next_run', 'Unknown')}")
        print(f"  🔄 运行中: {scheduler.get('is_running', False)}")
    else:
        print(f"  ❌ 获取状态失败: {r.status_code}")
    
    # 2. 查看错误统计
    print("\n📊 错误统计:")
    r = requests.get(f"{BASE_URL}/api/v1/learning/errors/stats?days=1", timeout=5)
    if r.status_code == 200:
        data = r.json()
        stats = data.get('stats', {})
        print(f"  总错误数: {stats.get('total_errors', 0)}")
        print(f"  错误类型: {stats.get('error_types', {})}")
    else:
        print(f"  ❌ 获取错误统计失败: {r.status_code}")
    
    # 3. 查看模型信息
    print("\n📊 模型信息:")
    r = requests.get(f"{BASE_URL}/api/v1/learning/model/info", timeout=5)
    if r.status_code == 200:
        data = r.json()
        model = data.get('model', {})
        print(f"  存在: {model.get('exists')}")
        print(f"  路径: {model.get('path')}")
        print(f"  备份数: {len(model.get('backups', []))}")
    else:
        print(f"  ❌ 获取模型信息失败: {r.status_code}")
    
    print()


def test_manual_training():
    """测试手动训练"""
    print("="*70)
    print("测试 3: 手动触发训练")
    print("="*70)
    
    print("\n⚠️  注意：这将重新训练模型，可能需要几分钟...")
    response = input("是否继续？(y/n): ")
    
    if response.lower() != 'y':
        print("  已取消")
        return
    
    print("\n🔄 开始训练...")
    r = requests.post(
        f"{BASE_URL}/api/v1/learning/train",
        json={"days": 7},
        timeout=300  # 5 分钟超时
    )
    
    if r.status_code == 200:
        data = r.json()
        if data.get('success'):
            result = data.get('result', {})
            print(f"  ✅ 训练成功！")
            print(f"  📊 训练样本: {result.get('training_samples', 0)}")
            print(f"  🎯 Precision: {result.get('precision', 0):.3f}")
            print(f"  🎯 Recall: {result.get('recall', 0):.3f}")
            print(f"  🎯 F1 Score: {result.get('f1', 0):.3f}")
            print(f"  📝 使用错误样本: {result.get('error_samples_used', 0)}")
        else:
            print(f"  ❌ 训练失败: {data.get('message')}")
    else:
        print(f"  ❌ 请求失败: {r.status_code}")
    
    print()


def main():
    """主测试流程"""
    print("\n" + "="*70)
    print("FastText 持续学习系统测试")
    print("="*70 + "\n")
    
    try:
        # 测试错误收集
        test_error_collector()
        
        # 等待错误写入
        print("⏳ 等待错误样本写入...")
        import time
        time.sleep(2)
        
        # 测试监控 API
        test_monitoring_api()
        
        # 测试手动训练（可选）
        # test_manual_training()
        
        print("="*70)
        print("✅ 测试完成")
        print("="*70)
        
    except Exception as e:
        print(f"\n❌ 测试失败: {e}")
        import traceback
        traceback.print_exc()


if __name__ == "__main__":
    main()

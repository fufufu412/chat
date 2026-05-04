"""
V2 智能搜索性能测试（带时间记录）
"""
import requests
import json
import time
from datetime import datetime

BASE_URL = "http://localhost:8080"

class Timer:
    """计时器"""
    def __init__(self, name):
        self.name = name
        self.start_time = None
        self.end_time = None
    
    def __enter__(self):
        self.start_time = time.time()
        return self
    
    def __exit__(self, *args):
        self.end_time = time.time()
        self.duration = self.end_time - self.start_time
    
    @property
    def elapsed(self):
        if self.start_time and self.end_time:
            return self.end_time - self.start_time
        return 0


def add_test_data():
    """添加测试数据"""
    print("\n" + "="*80)
    print("步骤 1: 添加测试数据")
    print("="*80)
    
    memories = [
        {"user_id": "perf_test", "content": "我是张三，住在深圳"},
        {"user_id": "perf_test", "content": "我昨天去了北京出差"},
        {"user_id": "perf_test", "content": "我的朋友李四是医生"},
        {"user_id": "perf_test", "content": "我喜欢打篮球和游泳"},
        {"user_id": "perf_test", "content": "我的工作是在腾讯做软件工程师"},
    ]
    
    print(f"\n📤 添加 {len(memories)} 条记忆...")
    
    with Timer("批量添加") as timer:
        response = requests.post(
            f"{BASE_URL}/api/v2/memory/add-batch",
            json={"memories": memories},
            timeout=60
        )
    
    if response.status_code == 200:
        data = response.json()
        print(f"✅ 添加成功: {data.get('success_count', 0)}/{data.get('total', 0)}")
        print(f"⏱️  耗时: {timer.elapsed:.2f} 秒")
        return True
    else:
        print(f"❌ 添加失败: {response.status_code}")
        return False


def test_semantic_search():
    """测试语义搜索"""
    print("\n" + "="*80)
    print("步骤 2: 测试语义搜索")
    print("="*80)
    
    query = "张三的工作是什么"
    print(f"\n🔍 查询: '{query}'")
    
    with Timer("语义搜索") as timer:
        response = requests.post(
            f"{BASE_URL}/api/v2/memory/search",
            json={
                "user_id": "perf_test",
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
        print(f"⏱️  耗时: {timer.elapsed:.2f} 秒")
        print(f"📊 意图类型: {data.get('intent', {}).get('intent_type', 'N/A')}")
        print(f"📊 置信度: {data.get('intent', {}).get('confidence', 0):.2f}")
        print(f"📊 结果数: {data.get('total', 0)}")
        
        if data.get('results'):
            print(f"\n📝 搜索结果 (Top 3):")
            for i, result in enumerate(data['results'][:3], 1):
                print(f"  {i}. {result.get('text', 'N/A')}")
                print(f"     分数: {result.get('score', 0):.3f}")
    else:
        print(f"❌ 失败: {response.status_code}")
        print(f"⏱️  耗时: {timer.elapsed:.2f} 秒")


def test_multi_hop_search():
    """测试多跳搜索"""
    print("\n" + "="*80)
    print("步骤 3: 测试多跳搜索")
    print("="*80)
    
    query = "张三的朋友是谁"
    print(f"\n🔍 查询: '{query}'")
    
    with Timer("多跳搜索") as timer:
        response = requests.post(
            f"{BASE_URL}/api/v2/memory/search",
            json={
                "user_id": "perf_test",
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
        print(f"⏱️  耗时: {timer.elapsed:.2f} 秒")
        print(f"📊 意图类型: {data.get('intent', {}).get('intent_type', 'N/A')}")
        print(f"📊 源实体: {data.get('intent', {}).get('source_entity', 'N/A')}")
        print(f"📊 置信度: {data.get('intent', {}).get('confidence', 0):.2f}")
        print(f"📊 语义结果: {data.get('total', 0)} 条")
        print(f"📊 多跳路径: {data.get('multi_hop_total', 0)} 条")
        
        if data.get('results'):
            print(f"\n📝 语义搜索结果 (Top 2):")
            for i, result in enumerate(data['results'][:2], 1):
                print(f"  {i}. {result.get('text', 'N/A')}")
                print(f"     分数: {result.get('score', 0):.3f}")
    else:
        print(f"❌ 失败: {response.status_code}")
        print(f"⏱️  耗时: {timer.elapsed:.2f} 秒")


def test_complex_multi_hop():
    """测试复杂多跳查询"""
    print("\n" + "="*80)
    print("步骤 4: 测试复杂多跳查询")
    print("="*80)
    
    query = "张三怎么认识李四"
    print(f"\n🔍 查询: '{query}'")
    
    with Timer("复杂多跳查询") as timer:
        response = requests.post(
            f"{BASE_URL}/api/v2/memory/search",
            json={
                "user_id": "perf_test",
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
        print(f"⏱️  耗时: {timer.elapsed:.2f} 秒")
        print(f"📊 意图类型: {data.get('intent', {}).get('intent_type', 'N/A')}")
        print(f"📊 源实体: {data.get('intent', {}).get('source_entity', 'N/A')}")
        print(f"📊 目标实体: {data.get('intent', {}).get('target_entity', 'N/A')}")
        print(f"📊 语义结果: {data.get('total', 0)} 条")
        print(f"📊 多跳路径: {data.get('multi_hop_total', 0)} 条")
    else:
        print(f"❌ 失败: {response.status_code}")
        print(f"⏱️  耗时: {timer.elapsed:.2f} 秒")


def test_disable_smart_search():
    """测试禁用智能搜索"""
    print("\n" + "="*80)
    print("步骤 5: 测试禁用智能搜索")
    print("="*80)
    
    query = "张三的工作"
    print(f"\n🔍 查询: '{query}' (禁用智能搜索)")
    
    with Timer("禁用智能搜索") as timer:
        response = requests.post(
            f"{BASE_URL}/api/v2/memory/search",
            json={
                "user_id": "perf_test",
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
        print(f"⏱️  耗时: {timer.elapsed:.2f} 秒")
        print(f"📊 意图类型: {data.get('intent', {}).get('intent_type', 'N/A')}")
        print(f"📊 结果数: {data.get('total', 0)}")
        
        if data.get('results'):
            print(f"\n📝 搜索结果 (Top 2):")
            for i, result in enumerate(data['results'][:2], 1):
                print(f"  {i}. {result.get('text', 'N/A')}")
                print(f"     分数: {result.get('score', 0):.3f}")
    else:
        print(f"❌ 失败: {response.status_code}")
        print(f"⏱️  耗时: {timer.elapsed:.2f} 秒")


def print_summary(timers):
    """打印性能总结"""
    print("\n" + "="*80)
    print("性能测试总结")
    print("="*80)
    
    print(f"\n{'测试项':<25} {'耗时(秒)':<12} {'占比':<10}")
    print("-" * 80)
    
    total_time = sum(t.elapsed for t in timers)
    
    for timer in timers:
        percentage = (timer.elapsed / total_time * 100) if total_time > 0 else 0
        print(f"{timer.name:<25} {timer.elapsed:<12.2f} {percentage:>6.1f}%")
    
    print("-" * 80)
    print(f"{'总计':<25} {total_time:<12.2f} {'100.0%':>6}")
    print()
    
    # 性能分析
    print("📊 性能分析:")
    llm_time = sum(t.elapsed for t in timers if "多跳" in t.name or "语义搜索" in t.name)
    search_time = sum(t.elapsed for t in timers if "搜索" in t.name or "查询" in t.name)
    
    print(f"  - 添加数据: {timers[0].elapsed:.2f} 秒 (包含 LLM 实体提取)")
    print(f"  - 搜索总计: {search_time:.2f} 秒")
    print(f"  - 平均搜索: {search_time/4:.2f} 秒")
    print()
    
    if llm_time > 0:
        print("💡 优化建议:")
        print(f"  - LLM 意图识别耗时较长，可考虑缓存常见查询的意图")
        print(f"  - 多跳查询未找到路径，可能需要更多关系数据")
        print(f"  - 禁用智能搜索后速度更快，适合简单查询场景")


def main():
    """运行完整测试流程"""
    print("\n" + "🚀" * 40)
    print("V2 智能搜索性能测试")
    print(f"测试时间: {datetime.now().strftime('%Y-%m-%d %H:%M:%S')}")
    print("🚀" * 40)
    
    timers = []
    
    # 步骤 1: 添加测试数据
    if not add_test_data():
        print("\n❌ 添加测试数据失败，终止测试")
        return
    
    # 等待数据索引
    print("\n⏳ 等待数据索引...")
    time.sleep(2)
    
    # 步骤 2-5: 各种搜索测试
    tests = [
        ("语义搜索", test_semantic_search),
        ("多跳搜索", test_multi_hop_search),
        ("复杂多跳查询", test_complex_multi_hop),
        ("禁用智能搜索", test_disable_smart_search),
    ]
    
    for test_name, test_func in tests:
        try:
            with Timer(test_name) as timer:
                test_func()
            timers.append(timer)
        except Exception as e:
            print(f"❌ {test_name} 测试失败: {e}")
            import traceback
            traceback.print_exc()
    
    # 打印性能总结
    print_summary(timers)
    
    print("\n" + "="*80)
    print("✅ 测试完成")
    print("="*80)


if __name__ == "__main__":
    main()

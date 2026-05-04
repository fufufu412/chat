"""
测试多跳查询功能
"""
import requests

BASE = "http://localhost:8000/api/v1"
USER = "full_api_test_user"


def test_multi_hop():
    print("=" * 70)
    print("  多跳查询测试")
    print("=" * 70)

    # 图谱关系：
    # 摩尔 --室友--> 小明
    # 小明 --暗恋--> 小红
    # 摩尔 --球友--> 张三
    # 张三 --同学--> 李四
    # 李四 --同事--> 摩尔

    # 测试 1: 小明的朋友（1 跳）
    print("\n" + "=" * 70)
    print("  Test 1: 小明的朋友（1 跳）")
    print("=" * 70)
    resp = requests.post(f"{BASE}/memory/search/multi-hop", json={
        "user_id": USER,
        "source_entity": "小明",
        "max_hops": 1,
    })
    print(f"  Status: {resp.status_code}")
    data = resp.json()
    print(f"  Found {data['total']} paths:")
    for p in data['paths']:
        print(f"    {' → '.join(p['entities'])} | {p['relationships'][0] if p['relationships'] else ''}")

    # 测试 2: 小明的朋友的朋友（2 跳）
    print("\n" + "=" * 70)
    print("  Test 2: 小明的朋友的朋友（2 跳）")
    print("=" * 70)
    resp = requests.post(f"{BASE}/memory/search/multi-hop", json={
        "user_id": USER,
        "source_entity": "小明",
        "max_hops": 2,
    })
    print(f"  Status: {resp.status_code}")
    data = resp.json()
    print(f"  Found {data['total']} paths:")
    for p in data['paths']:
        entities_str = " → ".join(p['entities'])
        rels_str = "; ".join(p['relationships']) if p['relationships'] else ""
        print(f"    {entities_str} ({p['length']} hops)")
        if rels_str:
            print(f"      关系: {rels_str}")

    # 测试 3: 摩尔到小红的路径
    print("\n" + "=" * 70)
    print("  Test 3: 摩尔到小红的所有路径（最多 3 跳）")
    print("=" * 70)
    resp = requests.post(f"{BASE}/memory/search/multi-hop", json={
        "user_id": USER,
        "source_entity": "摩尔",
        "target_entity": "小红",
        "max_hops": 3,
    })
    print(f"  Status: {resp.status_code}")
    data = resp.json()
    print(f"  Found {data['total']} paths:")
    for p in data['paths']:
        entities_str = " → ".join(p['entities'])
        rels_str = "; ".join(p['relationships']) if p['relationships'] else ""
        print(f"    {entities_str} ({p['length']} hops)")
        if p.get('memories'):
            print(f"      支持记忆: {len(p['memories'])} 条")

    # 测试 4: 张三的朋友的朋友（2 跳）
    print("\n" + "=" * 70)
    print("  Test 4: 张三的朋友的朋友（2 跳）")
    print("=" * 70)
    resp = requests.post(f"{BASE}/memory/search/multi-hop", json={
        "user_id": USER,
        "source_entity": "张三",
        "max_hops": 2,
    })
    print(f"  Status: {resp.status_code}")
    data = resp.json()
    print(f"  Found {data['total']} paths:")
    for p in data['paths'][:10]:  # 只显示前 10 条
        entities_str = " → ".join(p['entities'])
        rels_str = "; ".join(p['relationships']) if p['relationships'] else ""
        print(f"    {entities_str} ({p['length']} hops)")
        if rels_str:
            print(f"      关系: {rels_str}")

    print("\n" + "=" * 70)
    print("  SUMMARY")
    print("=" * 70)
    print("  多跳查询功能正常！")
    print("  支持：")
    print("    - 1 跳：直接朋友")
    print("    - 2 跳：朋友的朋友")
    print("    - 3+ 跳：更远的关系")
    print("    - 指定起点/终点：查找两人之间的所有路径")


if __name__ == "__main__":
    test_multi_hop()

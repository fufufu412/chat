"""全路径 API 综合测试 — 覆盖所有端点，记录时间开销和准确率

测试矩阵 (16 个端点):
  ── 基础 ──
  [T01] GET  /health
  ── 记忆管理 ──
  [T02] DELETE /api/v1/memory/all            (清空)
  [T03] POST   /api/v1/memory/add            (添加 × 6)
  [T04] GET    /api/v1/memory/{memory_id}    (查询单条)
  [T05] POST   /api/v1/memory/update         (更新)
  [T06] POST   /api/v1/memory/delete         (删除单条)
  ── 搜索 ──
  [T07] POST   /api/v1/memory/search         (语义搜索)
  [T08] POST   /api/v1/memory/search         (隐式意图)
  [T09] POST   /api/v1/memory/search/triple  (三元组搜索)
  [T10] POST   /api/v1/memory/search/as_of   (时间点搜索)
  ── 知识图谱 ──
  [T11] GET    /api/v1/memory/graph/{uid}    (图谱)
  [T12] GET    /api/v1/memory/triples/{uid}  (三元组列表)
  [T13] GET    /api/v1/memory/timeline/{uid}/{entity}
  ── 用户与统计 ──
  [T14] GET    /api/v1/memory/users
  [T15] GET    /api/v1/memory/stats/{uid}
  [T16] GET    /api/v1/memory/history/{uid}
"""

import json
import time
import sys
import requests

BASE = "http://127.0.0.1:8000"
API  = f"{BASE}/api/v1/memory"
USER = "full_api_test_user"

# ── helpers ──────────────────────────────────────────────────────────────────

class Timer:
    def __enter__(self):
        self.start = time.perf_counter()
        return self
    def __exit__(self, *a):
        self.elapsed = time.perf_counter() - self.start

results = []  # (test_id, name, passed, elapsed_ms, detail)

def record(tid: str, name: str, passed: bool, elapsed: float, detail: str = ""):
    results.append((tid, name, passed, elapsed * 1000, detail))
    status = "\u2713 PASS" if passed else "\u2717 FAIL"
    print(f"  [{tid}] {status}  {elapsed*1000:7.0f}ms  {name}")
    if detail and not passed:
        print(f"         \u2514\u2500 {detail}")


def hr(title):
    print(f"\n{'='*70}\n  {title}\n{'='*70}")

# stored memory ids populated during T03
memory_ids = []

# ─────────────────────────────────────────────────────────────────────────────
def main():
    global memory_ids

    print(f"Memory Service Full API Test")
    print(f"Base URL : {BASE}")
    print(f"User     : {USER}")
    t_total_start = time.perf_counter()

    # ── T01: Health check ────────────────────────────────────────────────────
    hr("T01: GET /health")
    with Timer() as t:
        r = requests.get(f"{BASE}/health")
    ok = r.status_code == 200 and r.json().get("status") == "healthy"
    record("T01", "Health check", ok, t.elapsed, r.text[:120])

    # ── T02: Delete all ──────────────────────────────────────────────────────
    hr("T02: DELETE /api/v1/memory/all")
    with Timer() as t:
        r = requests.delete(f"{API}/all")
    data = r.json()
    ok = r.status_code == 200 and data.get("success")
    record("T02", "Delete all", ok, t.elapsed,
           f"deleted_memories={data.get('deleted_memories')}, redis_keys={data.get('deleted_redis_keys')}")
    time.sleep(1)

    # ── T03: Add memories ────────────────────────────────────────────────────
    hr("T03: POST /api/v1/memory/add  (x6)")
    memories = [
        "摩尔在深圳南山区工作，是一名Python后端工程师",
        "摩尔喜欢打篮球，每周末都会去深圳湾体育中心",
        "摩尔最喜欢的食物是重庆火锅和烤鱼",
        "小明在北京朝阳区上班，做前端开发",
        "张三喜欢跑步，每天早上六点在奥森公园慢跑",
        "李四是一名数据科学家，擅长机器学习和深度学习",
    ]
    add_pass = 0
    add_total_time = 0.0
    for mem in memories:
        with Timer() as t:
            r = requests.post(f"{API}/add", json={"user_id": USER, "content": mem})
        add_total_time += t.elapsed
        d = r.json()
        if d.get("success") and d.get("event") == "ADD":
            add_pass += 1
            memory_ids.append(d["memory_id"])
            print(f"    ADD  {t.elapsed*1000:6.0f}ms  {mem[:40]}...  id={d['memory_id'][:8]}")
        else:
            print(f"    FAIL {t.elapsed*1000:6.0f}ms  {mem[:40]}...  event={d.get('event')}")
        time.sleep(2)  # 等待实体抽取
    record("T03", f"Add memories ({add_pass}/6)", add_pass == 6, add_total_time,
           f"total={add_total_time*1000:.0f}ms, avg={add_total_time/6*1000:.0f}ms")

    if len(memory_ids) < 3:
        print("\n\u2717 Not enough memories added, aborting remaining tests.")
        print_summary(time.perf_counter() - t_total_start)
        return

    # ── T04: Get single memory ───────────────────────────────────────────────
    hr("T04: GET /api/v1/memory/{memory_id}")
    target_id = memory_ids[0]
    with Timer() as t:
        r = requests.get(f"{API}/{target_id}")
    data = r.json()
    ok = r.status_code == 200 and data.get("success") and data.get("memory") is not None
    detail = f"text={data.get('memory', {}).get('text', '')[:50]}"
    record("T04", "Get single memory", ok, t.elapsed, detail)

    # ── T05: Update memory ───────────────────────────────────────────────────
    hr("T05: POST /api/v1/memory/update")
    update_id = memory_ids[0]
    with Timer() as t:
        r = requests.post(f"{API}/update", json={
            "user_id": USER,
            "memory_id": update_id,
            "new_content": "摩尔在深圳南山区工作，是一名高级Python后端工程师，有5年经验"
        })
    data = r.json()
    ok = r.status_code == 200 and data.get("success")
    record("T05", f"Update memory (event={data.get('event')})", ok, t.elapsed)

    # ── T06: Delete single memory ────────────────────────────────────────────
    hr("T06: POST /api/v1/memory/delete")
    del_id = memory_ids[-1]  # 删除最后一条（李四）
    with Timer() as t:
        r = requests.post(f"{API}/delete", json={
            "user_id": USER,
            "memory_id": del_id
        })
    data = r.json()
    ok = r.status_code == 200 and data.get("success")
    record("T06", "Delete single memory", ok, t.elapsed)

    # ── T07: Semantic search (direct) ────────────────────────────────────────
    hr("T07: POST /api/v1/memory/search (direct: '摩尔做什么工作')")
    with Timer() as t:
        r = requests.post(f"{API}/search", json={
            "user_id": USER, "query": "摩尔做什么工作", "limit": 10
        })
    data = r.json()
    ok = data.get("success") and data["total"] > 0
    top_text = data["results"][0]["text"] if data.get("results") else ""
    top_score = data["results"][0]["score"] if data.get("results") else 0
    # Check if "工程师" or "Python" appears in ANY of the returned results (top-N)
    hit = any(
        "工程师" in res["text"] or "Python" in res["text"]
        for res in data.get("results", [])
    )
    for i, res in enumerate(data.get("results", [])):
        marker = "<<" if ("工程师" in res["text"] or "Python" in res["text"]) else ""
        print(f"    #{i+1} score={res['score']:.4f}  {res['text'][:50]} {marker}")
    record("T07", f"Semantic search (top_score={top_score:.4f}, hit={'Y' if hit else 'N'})",
           ok and hit, t.elapsed,
           f"total={data['total']}, top='{top_text[:50]}'")

    # ── T08: Implicit intent search ──────────────────────────────────────────
    hr("T08: POST /api/v1/memory/search (implicit intent tests)")
    implicit_tests = [
        ("晚上吃什么",        "食物|火锅|烤鱼"),
        ("周末去哪里玩",      "篮球|体育中心|周末"),
        ("帮我写个Python脚本", "工程师|Python"),
        ("我好饿啊",          "食物|火锅|烤鱼"),
        ("附近有什么运动场地", "篮球|体育中心|跑步"),
        ("推荐个餐厅",        "火锅|烤鱼|食物"),
    ]
    implicit_pass = 0
    implicit_total_time = 0.0
    for query, keywords in implicit_tests:
        with Timer() as t:
            r = requests.post(f"{API}/search", json={
                "user_id": USER, "query": query, "limit": 3
            })
        implicit_total_time += t.elapsed
        data = r.json()
        top_text = data["results"][0]["text"] if data.get("results") else ""
        top_score = data["results"][0]["score"] if data.get("results") else 0
        # Check if any keyword matches in top-3
        hit = any(
            any(kw in res["text"] for kw in keywords.split("|"))
            for res in data.get("results", [])
        )
        status = "\u2713" if hit else "\u2717"
        print(f"    {status} '{query}' → score={top_score:.4f} '{top_text[:45]}'")
        if hit:
            implicit_pass += 1

    accuracy = implicit_pass / len(implicit_tests) * 100
    record("T08", f"Implicit intent ({implicit_pass}/{len(implicit_tests)}, acc={accuracy:.0f}%)",
           implicit_pass >= 4, implicit_total_time,
           f"avg={implicit_total_time/len(implicit_tests)*1000:.0f}ms")

    # ── T09: Triple search ───────────────────────────────────────────────────
    hr("T09: POST /api/v1/memory/search/triple")
    with Timer() as t:
        r = requests.post(f"{API}/search/triple", json={
            "user_id": USER, "source_entity": "摩尔"
        })
    data = r.json()
    ok = r.status_code == 200 and data.get("success")
    record("T09", f"Triple search (total={data.get('total', 0)})", ok, t.elapsed)

    # ── T10: Point-in-time search ────────────────────────────────────────────
    hr("T10: POST /api/v1/memory/search/as_of")
    with Timer() as t:
        r = requests.post(f"{API}/search/as_of", params={
            "user_id": USER,
            "as_of": "2030-01-01T00:00:00Z",
            "limit": 10
        })
    data = r.json()
    ok = r.status_code == 200 and data.get("success")
    record("T10", f"Point-in-time search (total={data.get('total', 0)})", ok, t.elapsed)

    # ── T11: User graph ──────────────────────────────────────────────────────
    hr("T11: GET /api/v1/memory/graph/{user_id}")
    with Timer() as t:
        r = requests.get(f"{API}/graph/{USER}")
    data = r.json()
    ok = r.status_code == 200 and data.get("success")
    nodes = len(data.get("nodes", []))
    edges = len(data.get("edges", []))
    record("T11", f"User graph (nodes={nodes}, edges={edges})", ok, t.elapsed)

    # ── T12: User triples ────────────────────────────────────────────────────
    hr("T12: GET /api/v1/memory/triples/{user_id}")
    with Timer() as t:
        r = requests.get(f"{API}/triples/{USER}")
    data = r.json()
    ok = r.status_code == 200 and isinstance(data, list)
    record("T12", f"User triples (count={len(data)})", ok, t.elapsed)

    # ── T13: Entity timeline ─────────────────────────────────────────────────
    hr("T13: GET /api/v1/memory/timeline/{user_id}/{entity}")
    with Timer() as t:
        r = requests.get(f"{API}/timeline/{USER}/摩尔")
    data = r.json()
    ok = r.status_code == 200 and data.get("success")
    record("T13", f"Entity timeline (total={data.get('total', 0)})", ok, t.elapsed)

    # ── T14: List users ──────────────────────────────────────────────────────
    hr("T14: GET /api/v1/memory/users")
    with Timer() as t:
        r = requests.get(f"{API}/users")
    data = r.json()
    ok = r.status_code == 200 and data.get("success")
    users = data.get("users", [])
    our_user = [u for u in users if u.get("user_id") == USER]
    record("T14", f"List users (count={len(users)}, our_user={'found' if our_user else 'missing'})",
           ok and bool(our_user), t.elapsed)

    # ── T15: User stats ──────────────────────────────────────────────────────
    hr("T15: GET /api/v1/memory/stats/{user_id}")
    with Timer() as t:
        r = requests.get(f"{API}/stats/{USER}")
    data = r.json()
    ok = r.status_code == 200 and data.get("success")
    record("T15", f"User stats (memories={data.get('memory_count')}, entities={data.get('entity_count')})",
           ok, t.elapsed)

    # ── T16: Memory history ──────────────────────────────────────────────────
    hr("T16: GET /api/v1/memory/history/{user_id}")
    with Timer() as t:
        r = requests.get(f"{API}/history/{USER}")
    data = r.json()
    ok = r.status_code == 200 and data.get("success")
    record("T16", f"Memory history (total={data.get('total', 0)})", ok, t.elapsed)

    # ── Summary ──────────────────────────────────────────────────────────────
    total_elapsed = time.perf_counter() - t_total_start
    print_summary(total_elapsed)


def print_summary(total_elapsed):
    hr("TEST SUMMARY")
    passed = sum(1 for r in results if r[2])
    failed = sum(1 for r in results if not r[2])
    total  = len(results)

    print(f"\n  {'ID':<6} {'Test':<55} {'Status':<8} {'Time':>8}")
    print(f"  {'-'*6} {'-'*55} {'-'*8} {'-'*8}")
    for tid, name, ok, ms, _ in results:
        status = "\u2713 PASS" if ok else "\u2717 FAIL"
        print(f"  {tid:<6} {name:<55} {status:<8} {ms:7.0f}ms")

    print(f"\n  {'='*80}")
    print(f"  Total: {total} tests | Passed: {passed} | Failed: {failed} | Accuracy: {passed/total*100:.1f}%")
    print(f"  Total time: {total_elapsed:.1f}s")
    print(f"  {'='*80}")

    # Time breakdown
    search_tests = [r for r in results if r[0] in ("T07", "T08", "T09", "T10")]
    if search_tests:
        avg_search = sum(r[3] for r in search_tests) / len(search_tests)
        print(f"\n  Search avg latency: {avg_search:.0f}ms")

    add_test = [r for r in results if r[0] == "T03"]
    if add_test:
        print(f"  Add 6 memories total: {add_test[0][3]:.0f}ms (avg {add_test[0][3]/6:.0f}ms each)")

    if failed > 0:
        print(f"\n  FAILED TESTS:")
        for tid, name, ok, ms, detail in results:
            if not ok:
                print(f"    [{tid}] {name}")
                if detail:
                    print(f"           {detail}")

    sys.exit(0 if failed == 0 else 1)


if __name__ == "__main__":
    main()

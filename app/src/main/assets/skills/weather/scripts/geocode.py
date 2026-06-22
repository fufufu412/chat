#!/usr/bin/env python3
"""
地理编码脚本 — 调用 Open-Meteo Geocoding API 查询城市经纬度

依赖：Termux 自带 curl + Python3 标准库
API：https://open-meteo.com/（免费，无需 API Key）
"""

import argparse
import json
import subprocess
import sys
from urllib.parse import quote

TIMEOUT = 15


def build_url(name, count=5, language="zh"):
    encoded = quote(name, safe="")
    return (
        f"https://geocoding-api.open-meteo.com/v1/search"
        f"?name={encoded}&count={count}&language={language}&format=json"
    )


def curl_get(url):
    result = subprocess.run(
        [
            "curl", "-sS", "-m", str(TIMEOUT), "-L",
            "-H", "Accept: application/json",
            url,
        ],
        capture_output=True, text=True, timeout=TIMEOUT + 5,
    )
    if result.returncode != 0:
        raise RuntimeError(f"curl 失败 (exit={result.returncode}): {result.stderr.strip()}")
    return result.stdout


def build_output(data):
    results = data.get("results", [])
    if not results:
        return {"results": [], "message": "未找到匹配的城市"}

    output = []
    for r in results:
        entry = {
            "id": r.get("id"),
            "name": r.get("name"),
            "latitude": r.get("latitude"),
            "longitude": r.get("longitude"),
            "elevation": r.get("elevation"),
            "timezone": r.get("timezone"),
            "country_code": r.get("country_code"),
            "country": r.get("country"),
            "population": r.get("population"),
            "admin1": r.get("admin1"),
            "admin2": r.get("admin2"),
        }
        # 去空字段
        entry = {k: v for k, v in entry.items() if v is not None}
        output.append(entry)

    return {"results": output}


def main():
    parser = argparse.ArgumentParser(description="城市地理编码查询")
    parser.add_argument("name", type=str, help="城市名称（中英文均可）")
    parser.add_argument(
        "--count", "-n", type=int, default=5,
        help="返回结果数量（默认 5，最大 100）",
    )
    args = parser.parse_args()

    if not args.name.strip():
        print(json.dumps({"error": "错误: 城市名称不能为空"}, ensure_ascii=False))
        sys.exit(1)

    count = min(max(1, args.count), 100)

    url = build_url(args.name.strip(), count)
    try:
        raw = curl_get(url)
    except Exception as e:
        print(json.dumps({"error": f"请求失败: {e}"}, ensure_ascii=False))
        sys.exit(1)

    try:
        data = json.loads(raw)
    except json.JSONDecodeError:
        print(json.dumps({"error": f"API 返回非 JSON 数据: {raw[:200]}"}, ensure_ascii=False))
        sys.exit(1)

    if data.get("error"):
        print(json.dumps({"error": f"API 错误: {data.get('reason', data['error'])}"}, ensure_ascii=False))
        sys.exit(1)

    output = build_output(data)
    print(json.dumps(output, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()

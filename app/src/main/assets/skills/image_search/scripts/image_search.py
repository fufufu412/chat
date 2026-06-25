#!/usr/bin/env python3
"""
图片搜索脚本（基于 DuckDuckGo 图片搜索）

依赖：Termux 自带 curl + Python3 标准库

返回可直接展示的图片 URL 列表；--json 路径走 emit() 双通道输出。
"""
import argparse
import html
import json
import re
import subprocess
import sys
import urllib.parse

from output import emit, emit_error


SEARCH_URL = "https://duckduckgo.com/"
IJS_URL = "https://duckduckgo.com/i.js"
UA = (
    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
)
TIMEOUT = 20
VQD_PATTERN = re.compile(r"vqd=['\"]([^'\"]+)['\"]")
IMAGE_EXT_PATTERN = re.compile(r"\.(?:png|jpe?g|webp|gif)(?:[?#].*)?$", re.IGNORECASE)


def curl_get(url: str, headers: list[str] | None = None) -> str:
    command = [
        "curl", "-sS", "-m", str(TIMEOUT), "-L",
        "-H", f"User-Agent: {UA}",
        "-H", "Accept: text/html,application/xhtml+xml,application/json,*/*",
        "-H", "Accept-Language: zh-CN,zh;q=0.9,en;q=0.8",
        "-w", "\n%{http_code}",
    ]
    for header in headers or []:
        command.extend(["-H", header])
    command.append(url)

    result = subprocess.run(command, capture_output=True, text=True, timeout=TIMEOUT + 5)
    if result.returncode != 0:
        raise RuntimeError(f"curl 失败 (exit={result.returncode}): {result.stderr.strip()}")

    body, _, status_line = result.stdout.rpartition("\n")
    status = status_line.strip()
    if status != "200":
        raise RuntimeError(f"HTTP {status}: {body[:200]}")
    return body


def get_vqd(query: str) -> str:
    url = SEARCH_URL + "?" + urllib.parse.urlencode({"q": query})
    body = curl_get(url)
    match = VQD_PATTERN.search(body)
    if not match:
        raise RuntimeError("未能获取图片搜索令牌")
    return html.unescape(match.group(1))


def is_likely_image_url(url: str) -> bool:
    parsed = urllib.parse.urlparse(url)
    if parsed.scheme not in ("http", "https") or not parsed.netloc:
        return False
    return bool(IMAGE_EXT_PATTERN.search(parsed.path)) or "images" in parsed.netloc.lower()


def normalize_result(item: dict) -> dict | None:
    image_url = item.get("image") or item.get("thumbnail")
    if not image_url or not is_likely_image_url(image_url):
        return None

    return {
        "title": html.unescape(item.get("title") or "图片结果"),
        "imageUrl": image_url,
        "thumbnailUrl": item.get("thumbnail"),
        "sourceUrl": item.get("url"),
        "width": item.get("width"),
        "height": item.get("height"),
    }


def search_images(query: str, limit: int) -> list[dict]:
    vqd = get_vqd(query)
    params = {
        "l": "wt-wt",
        "o": "json",
        "q": query,
        "vqd": vqd,
        "f": ",,,",
        "p": "1",
    }
    url = IJS_URL + "?" + urllib.parse.urlencode(params)
    body = curl_get(url, ["Referer: https://duckduckgo.com/"])
    data = json.loads(body)

    results = []
    seen = set()
    for item in data.get("results", []):
        normalized = normalize_result(item)
        if not normalized:
            continue
        image_url = normalized["imageUrl"]
        if image_url in seen:
            continue
        seen.add(image_url)
        results.append(normalized)
        if len(results) >= limit:
            break
    return results


def format_text(query: str, results: list[dict]) -> str:
    if not results:
        return f"未找到与「{query}」相关的图片"

    lines = [f"「{query}」图片搜索结果（共 {len(results)} 条）：", ""]
    for index, item in enumerate(results, 1):
        title = item.get("title") or f"图片 {index}"
        image_url = item["imageUrl"]
        source_url = item.get("sourceUrl")
        lines.append(f"{index}. ![{title}]({image_url})")
        if source_url:
            lines.append(f"   来源: {source_url}")
    return "\n".join(lines)


def main():
    parser = argparse.ArgumentParser(description="图片搜索")
    parser.add_argument("query", help="图片搜索关键词")
    parser.add_argument("--limit", "-l", type=int, default=6, help="返回数量（默认 6）")
    parser.add_argument("--json", action="store_true", help="以 JSON 格式输出")
    args = parser.parse_args()

    query = args.query.strip()
    if not query:
        msg = "错误: 关键词不能为空"
        if args.json:
            emit_error(msg)
        else:
            print(msg)
        sys.exit(1)

    try:
        limit = min(max(1, args.limit), 12)
        results = search_images(query, limit)
    except Exception as e:
        msg = f"搜索失败: {e}"
        if args.json:
            emit_error(msg)
        else:
            print(msg)
        sys.exit(1)

    summary = format_text(query, results)
    if args.json:
        emit(summary, {"query": query, "results": results})
    else:
        print(summary)


if __name__ == "__main__":
    main()

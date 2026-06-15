#!/usr/bin/env python3
# -*- coding: utf-8 -*-

"""
DuckDuckGo HTML 搜索

依赖:
pip install beautifulsoup4

用法:
python search.py "Qwen Agent"
python search.py "DDPG温控系统" -c
"""

import argparse
import re
import subprocess
import sys
import urllib.parse

try:
    from bs4 import BeautifulSoup
except ImportError:
    print("请安装 beautifulsoup4")
    print("pip install beautifulsoup4")
    sys.exit(1)

UA = (
    "Mozilla/5.0 (Linux; Android 14) "
    "AppleWebKit/537.36 (KHTML, like Gecko) "
    "Chrome/120.0.0.0 Safari/537.36"
)

TIMEOUT = 15
MAX_CONTENT = 1000

BASE_URL = "https://html.duckduckgo.com/html/"


def curl_get(url: str) -> str:
    """获取网页"""

    result = subprocess.run(
        [
            "curl",
            "-sS",
            "-L",
            "-m",
            str(TIMEOUT),
            "-H",
            f"User-Agent: {UA}",
            "-H",
            "Accept-Language: zh-CN,zh;q=0.9,en;q=0.8",
            url,
        ],
        capture_output=True,
        text=True,
        timeout=TIMEOUT + 5,
    )

    if result.returncode != 0:
        raise RuntimeError(result.stderr)

    return result.stdout


def normalize_query(query: str) -> str:
    """去除中文之间的空格"""

    CJK = r"一-鿿"

    return re.sub(
        f"(?<=[{CJK}])\\s+(?=[{CJK}])",
        "",
        query,
    )


def search(query: str, limit: int = 5):
    """搜索"""

    query = normalize_query(query)

    encoded = urllib.parse.quote_plus(query)

    url = f"{BASE_URL}?q={encoded}"

    html = curl_get(url)

    soup = BeautifulSoup(html, "html.parser")

    results = []

    seen = set()

    for item in soup.select(".result"):

        title_el = item.select_one(".result__title a")

        if not title_el:
            continue

        title = title_el.get_text(" ", strip=True)

        href = title_el.get("href", "")

        if not href:
            continue

        if href.startswith("//"):
            href = "https:" + href

        if href in seen:
            continue

        seen.add(href)

        snippet_el = item.select_one(".result__snippet")

        snippet = (
            snippet_el.get_text(" ", strip=True)
            if snippet_el
            else ""
        )

        results.append(
            {
                "title": title,
                "url": href,
                "summary": snippet,
            }
        )

        if len(results) >= limit:
            break

    return results


def fetch_content(url: str) -> str:
    """抓取正文"""

    try:
        html = curl_get(url)
    except Exception:
        return ""

    soup = BeautifulSoup(html, "html.parser")

    for tag in soup(
            [
                "script",
                "style",
                "nav",
                "header",
                "footer",
                "aside",
                "iframe",
            ]
    ):
        tag.decompose()

    text = ""

    for selector in [
        "article",
        "main",
        ".content",
        "#content",
        ".article",
        ".post-content",
        "body",
    ]:
        node = soup.select_one(selector)

        if node:
            text = node.get_text(" ", strip=True)
            break

    text = re.sub(r"\s+", " ", text)

    return text[:MAX_CONTENT]


def search_with_content(
        query: str,
        limit: int,
        need_content: bool,
):
    results = search(query, limit)

    if need_content:
        for item in results:
            item["content"] = fetch_content(
                item["url"]
            )

    return results


def format_text(
        query: str,
        results: list,
        show_content: bool,
):
    if not results:
        return f"未找到与「{query}」相关的内容"

    lines = [
        f"「{query}」搜索结果（共 {len(results)} 条）",
        "",
    ]

    for idx, item in enumerate(results, 1):

        lines.append(
            f"{idx}. {item['title']}"
        )

        lines.append(
            f"   链接: {item['url']}"
        )

        if item.get("summary"):
            lines.append(
                f"   摘要: {item['summary']}"
            )

        if show_content and item.get("content"):
            lines.append(
                f"   内容: {item['content'][:150]}..."
            )

        lines.append("")

    return "\n".join(lines)


def main():
    parser = argparse.ArgumentParser()

    parser.add_argument(
        "query",
        help="搜索关键词",
    )

    parser.add_argument(
        "-l",
        "--limit",
        type=int,
        default=5,
    )

    parser.add_argument(
        "-c",
        "--content",
        action="store_true",
    )

    args = parser.parse_args()

    try:
        results = search_with_content(
            args.query,
            args.limit,
            args.content,
        )

        print(
            format_text(
                args.query,
                results,
                args.content,
            )
        )

    except Exception as e:
        print(f"搜索失败: {e}")
        sys.exit(1)


if __name__ == "__main__":
    main()
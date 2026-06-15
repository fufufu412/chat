#!/usr/bin/env python3
"""
网络搜索脚本（基于 Bing）
最小依赖：httpx + beautifulsoup4 + lxml
"""
import argparse
import asyncio
import html
import json
import re
import sys
import io

# Fix Windows encoding
if sys.platform == "win32":
    sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8', errors='replace')
    sys.stderr = io.TextIOWrapper(sys.stderr.buffer, encoding='utf-8', errors='replace')

try:
    import httpx
    from bs4 import BeautifulSoup
except ImportError:
    print("错误: 请安装依赖 pip install httpx beautifulsoup4 lxml", file=sys.stderr)
    sys.exit(1)

BASE_URL = "https://cn.bing.com"
SEARCH_URL = BASE_URL + "/search?q={query}&count={limit}"
UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

TIMEOUT = 15
MAX_CONTENT = 1000


async def http_get(url: str) -> str:
    """异步 HTTP GET"""
    async with httpx.AsyncClient(timeout=TIMEOUT, follow_redirects=True) as client:
        resp = await client.get(url, headers={"User-Agent": UA})
        resp.raise_for_status()
        return resp.text


async def search_bing(query: str, limit: int) -> list:
    """Bing 搜索"""
    encoded = query.replace(" ", "+")
    html_text = await http_get(SEARCH_URL.format(query=encoded, limit=limit))
    return parse_search_html(html_text, limit)


def parse_search_html(html_text: str, limit: int) -> list:
    """解析搜索结果"""
    soup = BeautifulSoup(html_text, "lxml")
    results = []
    seen_urls = set()

    for item in soup.select(".b_algo")[:limit]:
        title_el = item.select_one("h2 a")
        if not title_el:
            continue

        title = title_el.get_text(strip=True)
        url = title_el.get("href", "")

        if url in seen_urls or not url.startswith("http"):
            continue
        seen_urls.add(url)

        # 提取摘要
        summary_el = item.select_one(".b_caption p")
        summary = summary_el.get_text(strip=True) if summary_el else ""

        results.append({
            "url": url,
            "title": title,
            "summary": summary[:200] if summary else None,
        })

    return results


async def fetch_content(url: str) -> str:
    """获取页面正文"""
    try:
        html_text = await http_get(url)
    except:
        return ""

    soup = BeautifulSoup(html_text, "lxml")

    # 移除无关元素
    for tag in soup(["script", "style", "nav", "header", "footer", "aside", "iframe"]):
        tag.decompose()

    # 提取正文
    content = ""
    for selector in ["article", "main", ".content", "#content", ".article", ".post-content", "body"]:
        el = soup.select_one(selector)
        if el:
            content = el.get_text(strip=True)
            break

    # 清理
    content = re.sub(r"\s+", " ", content).strip()
    return content[:MAX_CONTENT] if len(content) > MAX_CONTENT else content


async def search_with_content(query: str, limit: int, fetch_content: bool) -> list:
    """搜索并可选获取内容"""
    results = await search_bing(query, limit)

    if fetch_content:
        for r in results:
            r["content"] = await fetch_content(r["url"])

    return results


def format_text(query: str, results: list, show_content: bool) -> str:
    """格式化输出"""
    if not results:
        return f"未找到与「{query}」相关的内容"

    lines = [f"「{query}」搜索结果（共 {len(results)} 条）：", ""]
    for i, r in enumerate(results, 1):
        title = r.get("title") or "未知标题"
        url = r.get("url")
        summary = r.get("summary")
        content = r.get("content") if show_content else None

        lines.append(f"{i}. **{title}**")
        lines.append(f"   链接: {url}")
        if summary:
            lines.append(f"   摘要: {summary[:100]}...")
        if content:
            lines.append(f"   内容: {content[:150]}...")
        lines.append("")

    return "\n".join(lines)


async def main_async():
    parser = argparse.ArgumentParser(description="网络搜索（Bing）")
    parser.add_argument("query", help="搜索关键词")
    parser.add_argument("--limit", "-l", type=int, default=5, help="返回数量（默认 5）")
    parser.add_argument("--json", action="store_true", help="JSON 格式输出")
    parser.add_argument("--content", "-c", action="store_true", help="获取页面正文")
    args = parser.parse_args()

    query = args.query.strip()
    if not query:
        print("错误: 搜索关键词不能为空", file=sys.stderr)
        sys.exit(1)

    try:
        results = await search_with_content(query, max(1, args.limit), args.content)
    except Exception as e:
        msg = f"搜索失败: {e}"
        if args.json:
            print(json.dumps({"error": msg, "query": query}, ensure_ascii=False))
        else:
            print(msg)
        sys.exit(1)

    if args.json:
        print(json.dumps(
            {"query": query, "results": results},
            ensure_ascii=False, indent=2,
        ))
    else:
        print(format_text(query, results, args.content))


def main():
    asyncio.run(main_async())


if __name__ == "__main__":
    main()
#!/usr/bin/env python3
"""
网络搜索脚本（基于 Bing）
依赖：curl（Termux 自带） + beautifulsoup4（纯 Python，pip install 即可）
"""
import argparse
import json
import re
import subprocess
import sys
import urllib.parse

BASE_URL = "https://www.bing.com"
UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

TIMEOUT = 15
MAX_CONTENT = 1000

# 检查依赖
try:
    from bs4 import BeautifulSoup
except ImportError:
    print("错误: 缺少依赖 beautifulsoup4，请先安装: pip install beautifulsoup4", file=sys.stderr)
    sys.exit(1)


def curl_get(url: str) -> str:
    """通过 curl 获取页面"""
    result = subprocess.run(
        [
            "curl", "-sS", "-m", str(TIMEOUT), "-L",
            "-H", f"User-Agent: {UA}",
            "-H", "Accept: text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            "-H", "Accept-Language: zh-CN,zh;q=0.9,en;q=0.8",
            "-b", "MUID=0",  # 避免 Bing 反爬弹验证码
            "-w", "\n%{http_code}",
            url,
        ],
        capture_output=True, text=True, timeout=TIMEOUT + 5,
    )
    if result.returncode != 0:
        raise RuntimeError(f"curl 失败 (exit={result.returncode}): {result.stderr.strip()}")
    body, _, status_line = result.stdout.rpartition("\n")
    status = status_line.strip()
    if status != "200":
        raise RuntimeError(f"HTTP {status}: {body[:200]}")
    return body


def parse_search_html(html_text: str, limit: int) -> list:
    """解析 Bing 搜索结果"""
    soup = BeautifulSoup(html_text, "html.parser")
    results = []
    seen_urls = set()

    for item in soup.find_all(class_="b_algo")[:limit]:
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


def fetch_content(url: str) -> str:
    """获取页面正文"""
    try:
        html_text = curl_get(url)
    except Exception:
        return ""

    soup = BeautifulSoup(html_text, "html.parser")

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


def normalize_query(query: str) -> str:
    """去除中文字符之间的空格，保留英文单词间的空格。

    中文空格会干扰 Bing 搜索，如"中国 地理 知识"应变为"中国地理知识"，
    而"Multi-Agent architecture"中英文间的空格需要保留。
    """
    CJK = r'一-鿿'
    # 仅去除：中文 → 空格 → 中文 的情况
    result = re.sub(f'(?<=[{CJK}])\\s+(?=[{CJK}])', '', query)
    return result


def search_with_content(query: str, limit: int, need_content: bool) -> list:
    """搜索并可选获取内容"""
    # 去除中文间空格，避免 Bing 拆词
    normalized = normalize_query(query)
    # Bing 期望空格用 + 连接
    encoded = urllib.parse.quote(normalized, safe="")
    encoded = encoded.replace("%20", "+")
    url = f"{BASE_URL}/search?q={encoded}&count={limit}&setlang=zh-Hans&cc=CN"
    html_text = curl_get(url)
    results = parse_search_html(html_text, limit)

    if need_content:
        for r in results:
            r["content"] = fetch_content(r["url"])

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


def main():
    parser = argparse.ArgumentParser(description="网络搜索（Bing）")
    parser.add_argument("query", help="搜索关键词")
    parser.add_argument("--limit", "-l", type=int, default=5, help="返回数量（默认 5）")
    parser.add_argument("--content", "-c", action="store_true", help="获取页面正文")
    args = parser.parse_args()

    query = args.query.strip()
    if not query:
        print("错误: 搜索关键词不能为空", file=sys.stderr)
        sys.exit(1)

    try:
        results = search_with_content(query, max(1, args.limit), args.content)
    except Exception as e:
        print(f"搜索失败: {e}")
        sys.exit(1)

    print(format_text(query, results, args.content))


if __name__ == "__main__":
    main()

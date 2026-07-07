#!/usr/bin/env python3
"""
音乐搜索脚本（基于 gequbao.com）

依赖：Termux 自带 curl + Python3 标准库

P1 协议化重构:--json 路径走 emit() 双通道输出
"""
import argparse
import html
import json
import re
import subprocess
import sys
import urllib.parse

# output 由 TermuxTool 通过 PYTHONPATH 注入
from output import emit, emit_error


BASE_URL = "http://www.gequbao.com"
SEARCH_URL = BASE_URL + "/s/{name}"
UA = (
    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
)

# 匹配 <a href="/music/NNN" ...>...</a>，captures: (1) href, (2) 整个 a 标签
MUSIC_LINK_PATTERN = re.compile(
    r'<a\b[^>]*?href="(/music/\d+(?:\.[a-z]+)?)"([^>]*)>(.*?)</a>',
    re.IGNORECASE | re.DOTALL,
)
# 匹配 a 标签上的 title="..." 属性
ATTR_TITLE_PATTERN = re.compile(
    r"""title\s*=\s*["']([^"']+)["']""",
    re.IGNORECASE,
)
# 匹配 a 内的 class="..." 属性
ATTR_CLASS_PATTERN = re.compile(
    r"""class\s*=\s*["']([^"']+)["']""",
    re.IGNORECASE,
)
# 剥掉 HTML 标签，保留文本
TAG_STRIP_PATTERN = re.compile(r"<[^>]+>")
# 多余空白
WS_PATTERN = re.compile(r"\s+")

# 常见分隔符（中英文 -、–、—、/、|）
SEPARATOR_PATTERN = re.compile(r"\s*[\-–—/|]\s*")

# 抓单页时使用的 title/meta 正则
PAGE_TITLE_PATTERN = re.compile(r"<title>(.*?)</title>", re.IGNORECASE | re.DOTALL)
META_OG_TITLE_PATTERN = re.compile(
    r'<meta[^>]+property=["\']og:title["\'][^>]+content=["\']([^"\']+)["\']',
    re.IGNORECASE,
)
META_DESC_PATTERN = re.compile(
    r'<meta[^>]+name=["\']description["\'][^>]+content=["\']([^"\']+)["\']',
    re.IGNORECASE,
)

TIMEOUT = 15


def curl_get(url: str) -> str:
    result = subprocess.run(
        [
            "curl", "-sS", "-m", str(TIMEOUT), "-L",
            "-H", f"User-Agent: {UA}",
            "-w", "\n%{http_code}",
            url,
        ],
        capture_output=True, text=True, timeout=TIMEOUT + 5,
    )
    if result.returncode != 0:
        raise RuntimeError(f"curl 失败 (exit={result.returncode}): {result.stderr.strip()}")
    body, _, status_line = result.stdout.rpartition("\n")
    if status_line.strip() != "200":
        raise RuntimeError(f"HTTP {status_line.strip()}: {body[:200]}")
    return body


def _clean_text(s: str) -> str:
    """去 HTML 标签 + 反转义 + 折叠空白"""
    s = TAG_STRIP_PATTERN.sub(" ", s)
    s = html.unescape(s)
    s = WS_PATTERN.sub(" ", s).strip()
    return s


def _split_title_artist(raw: str) -> tuple:
    """
    从原始文本中拆分出 (title, artist)。
    常见模式：
      "歌名 - 歌手"
      "歌名-歌手"
      "歌名 / 歌手"
      "歌名|歌手"
    返回 (title, artist) 或 (raw, None)
    """
    if not raw:
        return None, None
    parts = SEPARATOR_PATTERN.split(raw, maxsplit=1)
    if len(parts) == 2 and parts[0] and parts[1]:
        return parts[0].strip(), parts[1].strip()
    return raw, None


CHILD_CLASS_PATTERN = re.compile(
    r'<([a-z][a-z0-9]*)\b[^>]*?class=["\']([^"\']+)["\'][^>]*>(.*?)</\1>',
    re.IGNORECASE | re.DOTALL,
)


def _extract_from_a(attrs: str, inner_html: str) -> tuple:
    """
    从 <a> 标签的 attrs + inner HTML 提取 (title, artist)。
    优先级：
      1) a 标签的 title 属性
      2) a 内含 class 含 title / artist 的子元素
      3) a 内文本按 " - " 拆分
      4) 兜底：a 内纯文本作为 title
    """
    # 1) a 标签的 title 属性
    m = ATTR_TITLE_PATTERN.search(attrs)
    if m:
        return _split_title_artist(_clean_text(m.group(1)))

    # 2) 找内嵌的 class 含 "title" / "artist" 的子元素
    title = None
    artist = None
    for child in CHILD_CLASS_PATTERN.finditer(inner_html):
        classes = child.group(2)
        text = _clean_text(child.group(3))
        if not text:
            continue
        cls_lower = classes.lower()
        if "title" in cls_lower and "song" not in cls_lower.split():
            title = text
        elif "title" in cls_lower:
            title = text
        elif "artist" in cls_lower or "singer" in cls_lower:
            artist = text
    if title or artist:
        return title, artist

    # 3) a 内纯文本按分隔符拆
    inner_text = _clean_text(inner_html)
    if inner_text:
        t, a = _split_title_artist(inner_text)
        if a:
            return t, a

    # 4) 兜底
    return (inner_text or None), None


def _extract_from_music_page(url: str) -> tuple:
    """
    抓音乐详情页，从 <title> / og:title / meta description 提取 (title, artist)。
    用于搜索页无足够信息时的兜底。
    """
    try:
        html_text = curl_get(url)
    except Exception:
        return None, None

    # 优先 og:title
    m = META_OG_TITLE_PATTERN.search(html_text)
    if m:
        return _split_title_artist(_clean_text(m.group(1)))

    # 然后 <title>
    m = PAGE_TITLE_PATTERN.search(html_text)
    if m:
        raw = _clean_text(m.group(1))
        # 标题常带后缀 " - 歌曲下载" / " - 歌词"，尝试剥离
        for suffix in (" - 歌曲下载", " - 歌词", " - geqUbao", " - gequbao", " - 试听"):
            if raw.endswith(suffix):
                raw = raw[: -len(suffix)].strip()
                break
        return _split_title_artist(raw)

    return None, None


def search_music(name: str, limit: int) -> list:
    """
    搜索歌曲，返回结构化结果列表：
    [
        {"url": "...", "title": "歌名", "artist": "歌手"},
        ...
    ]
    """
    encoded = urllib.parse.quote(name)
    html_text = curl_get(SEARCH_URL.format(name=encoded))
    return parse_search_html(html_text, limit, fetch_missing=3)


def parse_search_html(html_text: str, limit: int, fetch_missing: int = 0) -> list:
    """
    纯函数：从搜索页 HTML 解析出结构化结果。
    可独立测试，不依赖网络。
    """
    results = []
    seen_urls = set()

    for match in MUSIC_LINK_PATTERN.finditer(html_text):
        href = match.group(1)
        attrs = match.group(2)
        inner_html = match.group(3)

        url = BASE_URL + href
        if url in seen_urls:
            continue
        seen_urls.add(url)

        title, artist = _extract_from_a(attrs, inner_html)

        # 搜索页没有 title/artist → 抓单页兜底
        if fetch_missing > 0 and (not title or not artist) and len(results) < fetch_missing:
            page_title, page_artist = _extract_from_music_page(url)
            if page_title:
                title = title or page_title
            if page_artist:
                artist = page_artist

        results.append({
            "url": url,
            "title": title,
            "artist": artist,
        })

        if len(results) >= limit:
            break

    return results


def format_text(query: str, results: list) -> str:
    if not results:
        return f"未找到与「{query}」相关的歌曲"

    lines = [f"「{query}」搜索结果（共 {len(results)} 条）：", ""]
    for i, r in enumerate(results, 1):
        title = r.get("title") or "未知歌名"
        artist = r.get("artist")
        label = f"{title} - {artist}" if artist else title
        lines.append(f"{i}. [{label}]({r['url']})")
    return "\n".join(lines)


def main():
    parser = argparse.ArgumentParser(description="歌曲搜索（gequbao.com）")
    parser.add_argument("name", help="歌曲名称")
    parser.add_argument("--limit", "-l", type=int, default=5, help="返回数量（默认 5）")
    parser.add_argument("--json", action="store_true", help="以 JSON 格式输出")
    args = parser.parse_args()

    query = args.name.strip()
    if not query:
        print("错误: 歌曲名不能为空", file=sys.stderr)
        sys.exit(1)

    try:
        results = search_music(query, max(1, args.limit))
    except Exception as e:
        msg = f"搜索失败: {e}"
        if args.json:
            emit_error(msg)
        else:
            print(msg)
        sys.exit(1)

    if args.json:
        # P1 协议化重构:双通道输出(摘要 + 产物落盘)
        payload = {"query": query, "results": results}
        summary = format_text(query, results)
        emit(summary, payload)
    else:
        print(format_text(query, results))


if __name__ == "__main__":
    main()
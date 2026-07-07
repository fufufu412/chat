#!/usr/bin/env python3
"""
网页获取脚本 — 抓取 URL 页面内容，过滤噪声，提取有用文本

依赖：Termux 自带 curl + Python3 标准库

P1 协议化重构:--json 路径走 emit() 双通道输出
"""
import argparse
import html
import ipaddress
import json
import re
import socket
import subprocess
import sys
import urllib.parse

# output 由 TermuxTool 通过 PYTHONPATH 注入
from output import emit, emit_error


UA = (
    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
)
TIMEOUT = 20

# ── HTML 过滤正则 ──────────────────────────────────────────

# 噪声标签：整块移除（含内容）
NOISE_TAGS = re.compile(
    r"<(script|style|nav|header|footer|aside|noscript|iframe|svg|canvas)"
    r"\b[^>]*>.*?</\1>",
    re.IGNORECASE | re.DOTALL,
)

# 自闭合噪声标签
NOISE_SELF_CLOSE = re.compile(
    r"<(script|style|nav|header|footer|aside|noscript|iframe|svg|canvas)\b[^>]*/>",
    re.IGNORECASE,
)

# 广告/噪声 div：class 或 id 含广告关键词
AD_PATTERN = re.compile(
    r'<div\b[^>]*(?:class|id)\s*=\s*["\'][^"\']*'
    r'(?:ad[-_]?box|ad[-_]?banner|ad[-_]?container|ad[-_]?wrapper|'
    r'ad[-_]?slot|ad[-_]?unit|advertisement|banner|promo|popup|'
    r'modal|cookie|subscribe|newsletter|sidebar|social|share|'
    r'comment|disqus|related|recommend|widget|footer[-_]?links|'
    r'header[-_]?nav|breadcrumb|pagination|crumb|toolbar|'
    r'cookie[-_]?notice|cookie[-_]?banner|gdpr|consent|'
    r'paywall|overlay|interstitial|sticky|floating|back[-_]?top)'
    r'[^"\']*["\'][^>]*>.*?</div>',
    re.IGNORECASE | re.DOTALL,
)

# 提取 <title>
TITLE_PATTERN = re.compile(r"<title>(.*?)</title>", re.IGNORECASE | re.DOTALL)

# 提取 <meta name="description" ...>
META_DESC_PATTERN = re.compile(
    r'<meta[^>]+name\s*=\s*["\']description["\'][^>]+content\s*=\s*["\']([^"\']+)["\']',
    re.IGNORECASE,
)
# 兼容 content 在 name 前面的写法
META_DESC_PATTERN2 = re.compile(
    r'<meta[^>]+content\s*=\s*["\']([^"\']+)["\'][^>]+name\s*=\s*["\']description["\']',
    re.IGNORECASE,
)

# 提取 <meta og:title>
META_OG_TITLE_PATTERN = re.compile(
    r'<meta[^>]+property\s*=\s*["\']og:title["\'][^>]+content\s*=\s*["\']([^"\']+)["\']',
    re.IGNORECASE,
)

# 正文区域标签（优先级从高到低）
ARTICLE_PATTERN = re.compile(
    r"<(article)\b[^>]*>(.*?)</\1>",
    re.IGNORECASE | re.DOTALL,
)
MAIN_PATTERN = re.compile(
    r"<(main)\b[^>]*>(.*?)</\1>",
    re.IGNORECASE | re.DOTALL,
)
SECTION_PATTERN = re.compile(
    r"<(section)\b[^>]*>(.*?)</\1>",
    re.IGNORECASE | re.DOTALL,
)
BODY_PATTERN = re.compile(
    r"<body\b[^>]*>(.*?)</body>",
    re.IGNORECASE | re.DOTALL,
)

# 剥掉 HTML 标签
TAG_STRIP = re.compile(r"<[^>]+>")
# 多余空白
WS_COLLAPSE = re.compile(r"\s+")
# 连续空行
BLANK_LINES = re.compile(r"\n{3,}")


# ── 工具函数 ──────────────────────────────────────────────

def curl_get(url: str) -> str:
    """通过 curl 获取页面 HTML"""
    result = subprocess.run(
        [
            "curl", "-sS", "-m", str(TIMEOUT), "-L",
            "-H", f"User-Agent: {UA}",
            "-H", "Accept: text/html,application/xhtml+xml,*/*",
            "-H", "Accept-Language: zh-CN,zh;q=0.9,en;q=0.8",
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
        raise RuntimeError(f"HTTP {status}")
    return body


def clean_text(s: str) -> str:
    """去 HTML 标签 + 反转义 + 折叠空白"""
    s = TAG_STRIP.sub(" ", s)
    s = html.unescape(s)
    s = WS_COLLAPSE.sub(" ", s).strip()
    return s


def remove_noise(html_text: str) -> str:
    """移除 HTML 中的噪声内容"""
    # 移除噪声标签块
    text = NOISE_TAGS.sub("", html_text)
    text = NOISE_SELF_CLOSE.sub("", text)
    # 移除广告/噪声 div
    text = AD_PATTERN.sub("", text)
    # 移除 HTML 注释
    text = re.sub(r"<!--.*?-->", "", text, flags=re.DOTALL)
    return text


def extract_metadata(html_text: str) -> dict:
    """提取页面元数据：标题、描述"""
    title = None
    desc = None

    # 优先 og:title
    m = META_OG_TITLE_PATTERN.search(html_text)
    if m:
        title = clean_text(m.group(1))

    # 然后 <title>
    if not title:
        m = TITLE_PATTERN.search(html_text)
        if m:
            raw = clean_text(m.group(1))
            # 剥离常见后缀
            for suffix in (" - ", " | ", " — ", " _ ", "·"):
                if suffix in raw:
                    raw = raw.split(suffix)[0].strip()
                    break
            title = raw

    # meta description
    m = META_DESC_PATTERN.search(html_text)
    if not m:
        m = META_DESC_PATTERN2.search(html_text)
    if m:
        desc = clean_text(m.group(1))

    return {"title": title, "description": desc}


def extract_content(html_text: str) -> str:
    """从 HTML 中提取正文文本，按优先级尝试语义标签"""
    cleaned = remove_noise(html_text)

    # 优先级 1: <article>
    for m in ARTICLE_PATTERN.finditer(cleaned):
        text = clean_text(m.group(2))
        if len(text) > 100:
            return text

    # 优先级 2: <main>
    for m in MAIN_PATTERN.finditer(cleaned):
        text = clean_text(m.group(2))
        if len(text) > 100:
            return text

    # 优先级 3: <section>（取最长的）
    best = ""
    for m in SECTION_PATTERN.finditer(cleaned):
        text = clean_text(m.group(2))
        if len(text) > len(best):
            best = text
    if len(best) > 100:
        return best

    # 优先级 4: <body> 整体清洗
    m = BODY_PATTERN.search(cleaned)
    if m:
        text = clean_text(m.group(1))
        if len(text) > 50:
            return text

    # 兜底：整体清洗
    text = clean_text(cleaned)
    return text


def fetch_url(url: str, max_length: int) -> dict:
    """
    获取 URL 页面内容，返回结构化结果：
    {
        "url": "...",
        "title": "...",
        "description": "...",
        "content": "..."
    }
    """
    html_text = curl_get(url)
    meta = extract_metadata(html_text)
    content = extract_content(html_text)

    # 清理正文：折叠连续空行
    content = BLANK_LINES.sub("\n\n", content)

    # 截断过长内容
    if len(content) > max_length:
        content = content[:max_length] + f"\n\n... (内容已截断，共 {len(content)} 字符)"

    return {
        "url": url,
        "title": meta["title"],
        "description": meta["description"],
        "content": content,
    }


def format_text(result: dict) -> str:
    """格式化为可读文本"""
    lines = []

    title = result.get("title")
    if title:
        lines.append(f"# {title}")

    desc = result.get("description")
    if desc:
        lines.append(f"\n> {desc}")

    lines.append(f"\nURL: {result['url']}")
    lines.append("\n---\n")

    content = result.get("content", "")
    if content:
        lines.append(content)
    else:
        lines.append("（未提取到有效内容）")

    return "\n".join(lines)


def validate_url(url: str) -> str:
    """验证并规范化 URL（包含 SSRF 防护）

    阶段 2.3 SSRF 防护：
    1. 强制 HTTPS（拒绝明文 HTTP，防中间人 + 路径嗅探）
    2. 解析后主机名做内网 IP 拒绝（host 部分可能是 IP 字面量或域名）
    3. 解析后主机名做 DNS 解析，对解析结果 IP 也做内网拒绝（防 DNS rebinding 提前拦截）
    """
    url = url.strip()
    if not url:
        raise ValueError("URL 不能为空")
    # 强制 HTTPS（不再自动补全为 https://，直接拒绝 http://）
    if url.startswith("http://"):
        raise ValueError("URL 必须使用 HTTPS，不允许明文 HTTP")
    if not url.startswith("https://"):
        url = "https://" + url
    # 基本格式校验
    parsed = urllib.parse.urlparse(url)
    if not parsed.netloc:
        raise ValueError("URL 格式无效，缺少域名")
    # 阶段 2.3: 主机名 IP 字面量拒绝（解析到内网/loopback/link-local 直接拒绝）
    hostname = parsed.hostname  # urllib 已处理 IDN/punycode/port
    if hostname:
        # 情况 A：主机名本身是 IP 字面量
        if _is_forbidden_ip_literal(hostname):
            raise ValueError(f"URL 主机名被拒绝（内网/loopback/link-local）: {hostname}")
        # 情况 B：主机名是域名，DNS 解析后检查（防 DNS rebinding 提前拦截）
        try:
            resolved_ips = socket.getaddrinfo(hostname, parsed.port or 443, type=socket.SOCK_STREAM)
        except socket.gaierror as e:
            raise ValueError(f"URL 域名解析失败: {e}")
        for family, _, _, _, sockaddr in resolved_ips:
            ip = sockaddr[0]
            if _is_forbidden_ip(family, ip):
                raise ValueError(f"URL 域名解析到内网/loopback/link-local: {hostname} -> {ip}")
    return url


def _is_forbidden_ip_literal(host: str) -> bool:
    """检查 IP 字面量是否在内网/loopback/link-local 黑名单中"""
    # IPv4
    try:
        packed = ipaddress.IPv4Address(host)
        return _is_forbidden_ip(socket.AF_INET, str(packed))
    except ipaddress.AddressValueError:
        pass
    # IPv6（含 IPv4-mapped IPv6，如 ::ffff:127.0.0.1）
    try:
        packed = ipaddress.IPv6Address(host)
        # 拆出 IPv4 部分（如有）
        if packed.ipv4_mapped:
            return _is_forbidden_ip(socket.AF_INET, str(packed.ipv4_mapped))
        return _is_forbidden_ip(socket.AF_INET6, str(packed))
    except ipaddress.AddressValueError:
        pass
    return False


def _is_forbidden_ip(family, ip: str) -> bool:
    """检查 IP 是否在 SSRF 黑名单中"""
    try:
        addr = ipaddress.ip_address(ip)
        # 1. loopback (127.0.0.0/8, ::1)
        if addr.is_loopback:
            return True
        # 2. private (RFC1918: 10/8, 172.16/12, 192.168/16, fc00::/7)
        if addr.is_private:
            return True
        # 3. link-local (169.254/16, fe80::/10) — 关键：拦截云元数据 169.254.169.254
        if addr.is_link_local:
            return True
        # 4. reserved / multicast / unspecified
        if addr.is_reserved or addr.is_multicast or addr.is_unspecified:
            return True
        return False
    except ValueError:
        return True  # 解析失败也拒绝（保守策略）


def main():
    parser = argparse.ArgumentParser(description="网页内容获取与提取")
    parser.add_argument("url", help="目标 URL")
    parser.add_argument(
        "--max-length", "-m", type=int, default=5000,
        help="返回文本最大字符数（默认 5000）",
    )
    parser.add_argument("--json", action="store_true", help="以 JSON 格式输出")
    args = parser.parse_args()

    try:
        url = validate_url(args.url)
    except ValueError as e:
        msg = f"错误: {e}"
        if args.json:
            emit_error(msg)
        else:
            print(msg)
        sys.exit(1)

    try:
        result = fetch_url(url, max(500, args.max_length))
    except Exception as e:
        msg = f"获取失败: {e}"
        if args.json:
            emit_error(msg)
        else:
            print(msg)
        sys.exit(1)

    if args.json:
        # P1 协议化重构:双通道输出
        summary = format_text(result)
        emit(summary, result)
    else:
        print(format_text(result))


if __name__ == "__main__":
    main()

"""
Merged MCP Server combining DOMShell HTTP Bridge and domShellProxy services.

Provides both:
- DOMShell browser automation tools (ls, cd, cat, grep, click, type_text, etc.)
- Local service tools (location, time, movie search, email, etc.)

Usage:
    # DOMShell tools require:
    export DOMSHELL_TOKEN=<your-token>   # from DOMShell Chrome extension
    export DOMSHELL_PORT=3001             # optional, default 3001

    # Server runs on http://0.0.0.0:8000/mcp by default
    python -m main.mcpServer
"""

import asyncio
import io
import json
import os
import shutil
import sys
from contextlib import asynccontextmanager
from typing import Any, Optional, Tuple

# Ensure local modules can be imported
sys.path.append(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8', errors='backslashreplace')
sys.stderr = io.TextIOWrapper(sys.stderr.buffer, encoding='utf-8', errors='backslashreplace')

from mcp import ClientSession, StdioServerParameters
from mcp.client.stdio import stdio_client
from mcp.server.fastmcp import FastMCP
from mcp.server.fastmcp.utilities.logging import get_logger
from mcp.server.transport_security import TransportSecuritySettings
from mcp.types import CallToolResult, TextContent

from config import get_config
from services.location_service import LocationService
from services.time_service import TimeService
from services.email_service import get_email_sender
from services.movie_search_service import MovieSearchService
from services.music_crawler_service import get_music_crawler_service

TAG = "mcpServer"

# ── Config / Services ────────────────────────────────────────────────
csv_directory = get_config('application', 'temp', 'csv_download')
default_email = get_config('user', 'QQ_Mail')
search_movies_api_url = get_config('application', 'search_movies', 'api_url')
search_movies_api_token = get_config('application', 'search_movies', 'api_token')

TOOL_DESCRIPTIONS = {
    'get_location_info': get_config('application', 'tools', 'get_location_info', 'description'),
    'get_current_time': get_config('application', 'tools', 'get_current_time', 'description'),
    'search_movies': get_config('application', 'tools', 'search_movies', 'description'),
    'send_email': get_config('application', 'tools', 'send_email', 'description'),
    'search_songs': get_config('application', 'tools', 'search_songs', 'description'),
}
TOOL_NAMES = {
    'get_location_info': get_config('application', 'tools', 'get_location_info', 'name'),
    'get_current_time': get_config('application', 'tools', 'get_current_time', 'name'),
    'search_movies': get_config('application', 'tools', 'search_movies', 'name'),
    'send_email': get_config('application', 'tools', 'send_email', 'name'),
    'search_songs': get_config('application', 'tools', 'search_songs', 'name'),
}

location_service = LocationService()
time_service = TimeService()
movie_search_service = MovieSearchService(
    csv_directory=csv_directory,
    api_url=search_movies_api_url,
    api_token=search_movies_api_token,
    default_email=default_email
)
email_sender = get_email_sender()
music_crawler_service = get_music_crawler_service()
logger = get_logger(TAG)

# ── FastMCP Server ────────────────────────────────────────────────────
_bridge_allowed_hosts = os.environ.get("BRIDGE_ALLOWED_HOSTS", "")
if _bridge_allowed_hosts:
    _hosts = [h.strip() for h in _bridge_allowed_hosts.split(",") if h.strip()]
    _transport_security = TransportSecuritySettings(
        enable_dns_rebinding_protection=True,
        allowed_hosts=_hosts,
    )
else:
    _transport_security = TransportSecuritySettings(enable_dns_rebinding_protection=False)

mcp = FastMCP(
    "mcpServer",
    log_level="INFO",
    host="0.0.0.0",
    port=8090,
    transport_security=_transport_security,
)


# ═══════════════════════════════════════════════════════════════════════
# DOMShell Browser Automation Tools
# ═══════════════════════════════════════════════════════════════════════

# ── Platform‑aware npx command ────────────────────────────────────────

def get_npx_command() -> str:
    if os.name == "nt":
        return shutil.which("npx.cmd") or "npx.cmd"
    return shutil.which("npx") or "npx"


DEFAULT_SERVER_CMD = get_npx_command()


def _build_server_args() -> list[str]:
    token = os.environ.get("DOMSHELL_TOKEN", "")
    if not token:
        raise RuntimeError("DOMSHELL_TOKEN environment variable is required.")
    port = os.environ.get("DOMSHELL_PORT", "3001")
    return [
        "-p", "@apireno/domshell",
        "domshell-proxy",
        "--port", port,
        "--token", token,
    ]


# ── Daemon session management ─────────────────────────────────────────

_daemon_session: Optional[ClientSession] = None
_daemon_context: Optional[Any] = None
_daemon_lock = asyncio.Lock()


async def _ensure_daemon() -> Tuple[ClientSession, bool]:
    global _daemon_session, _daemon_context

    async with _daemon_lock:
        if _daemon_session is not None:
            try:
                await asyncio.wait_for(
                    _daemon_session.call_tool("domshell_ls", {"options": "/"}),
                    timeout=2.0,
                )
                return _daemon_session, False
            except Exception:
                await _stop_daemon_locked()

        server_params = StdioServerParameters(
            command=DEFAULT_SERVER_CMD,
            args=_build_server_args(),
        )
        _daemon_context = stdio_client(server_params)
        read, write = await _daemon_context.__aenter__()
        _daemon_session = ClientSession(read, write)
        await _daemon_session.__aenter__()
        await _daemon_session.initialize()
        return _daemon_session, True


async def _stop_daemon_locked() -> None:
    global _daemon_session, _daemon_context

    if _daemon_session is not None:
        try:
            await _daemon_session.__aexit__(None, None, None)
        except Exception:
            pass
        _daemon_session = None

    if _daemon_context is not None:
        try:
            await _daemon_context.__aexit__(None, None, None)
        except Exception:
            pass
        _daemon_context = None


async def stop_daemon() -> None:
    async with _daemon_lock:
        await _stop_daemon_locked()


@asynccontextmanager
async def _tool_session(use_daemon: bool = True):
    if use_daemon:
        try:
            session, _ = await _ensure_daemon()
            yield session
            return
        except Exception:
            pass

    server_params = StdioServerParameters(
        command=DEFAULT_SERVER_CMD,
        args=_build_server_args(),
    )
    async with stdio_client(server_params) as (read, write):
        async with ClientSession(read, write) as session:
            await session.initialize()
            yield session


def _parse_result(result: CallToolResult) -> dict:
    if not result.content:
        return {"error": "empty result"}
    text_content = result.content[0]
    if not isinstance(text_content, TextContent):
        return {"error": f"unexpected content type: {type(text_content)}"}
    try:
        return json.loads(text_content.text)
    except json.JSONDecodeError:
        return {"_raw": text_content.text}


def _result_to_content(result: Any) -> list[TextContent]:
    if isinstance(result, dict):
        if "_raw" in result:
            return [TextContent(type="text", text=result["_raw"])]
        return [TextContent(
            type="text",
            text=json.dumps(result, indent=2, ensure_ascii=False)
        )]
    return [TextContent(type="text", text=str(result))]


# ── DOMShell Tools ────────────────────────────────────────────────────

@mcp.tool()
async def ls(path: str = "/") -> list[TextContent]:
    """List entries in the accessibility tree."""
    async with _tool_session(use_daemon=False) as session:
        result = await session.call_tool("domshell_ls", {"options": path})
    return _result_to_content(_parse_result(result))


@mcp.tool()
async def cd(path: str) -> list[TextContent]:
    """Change working directory in the accessibility tree."""
    async with _tool_session(use_daemon=False) as session:
        result = await session.call_tool("domshell_cd", {"path": path})
    return _result_to_content(_parse_result(result))


@mcp.tool()
async def cat(path: str) -> list[TextContent]:
    """Read element content from the accessibility tree."""
    async with _tool_session(use_daemon=False) as session:
        result = await session.call_tool("domshell_cat", {"name": path})
    return _result_to_content(_parse_result(result))


@mcp.tool()
async def grep(pattern: str) -> list[TextContent]:
    """Search for text pattern in the accessibility tree."""
    async with _tool_session(use_daemon=False) as session:
        result = await session.call_tool("domshell_grep", {"pattern": pattern})
    return _result_to_content(_parse_result(result))


@mcp.tool()
async def click(path: str) -> list[TextContent]:
    """Click an element in the browser."""
    async with _tool_session(use_daemon=False) as session:
        result = await session.call_tool("domshell_click", {"name": path})
    return _result_to_content(_parse_result(result))


@mcp.tool()
async def type_text(path: str, text: str) -> list[TextContent]:
    """Type text into an input element (focuses first, then types)."""
    async with _tool_session(use_daemon=False) as session:
        await session.call_tool("domshell_focus", {"name": path})
        result = await session.call_tool("domshell_type", {"text": text})
    return _result_to_content(_parse_result(result))


@mcp.tool()
async def open_url(url: str) -> list[TextContent]:
    """Navigate to a URL in Chrome."""
    async with _tool_session(use_daemon=False) as session:
        result = await session.call_tool("domshell_open", {"url": url})
    return _result_to_content(_parse_result(result))


@mcp.tool()
async def reload() -> list[TextContent]:
    """Reload the current page."""
    async with _tool_session(use_daemon=False) as session:
        result = await session.call_tool("domshell_reload", {})
    return _result_to_content(_parse_result(result))


@mcp.tool()
async def back() -> list[TextContent]:
    """Navigate back in browser history."""
    async with _tool_session(use_daemon=False) as session:
        result = await session.call_tool("domshell_back", {})
    return _result_to_content(_parse_result(result))


@mcp.tool()
async def forward() -> list[TextContent]:
    """Navigate forward in browser history."""
    async with _tool_session(use_daemon=False) as session:
        result = await session.call_tool("domshell_forward", {})
    return _result_to_content(_parse_result(result))


@mcp.tool()
async def daemon_start() -> list[TextContent]:
    """Start persistent daemon mode for faster subsequent calls."""
    try:
        session, created = await _ensure_daemon()
        return [TextContent(type="text", text=json.dumps({
            "daemon_started": True,
            "was_already_running": not created
        }))]
    except Exception as e:
        return [TextContent(type="text", text=json.dumps({"error": str(e)}))]


@mcp.tool()
async def daemon_stop() -> list[TextContent]:
    """Stop persistent daemon mode."""
    await stop_daemon()
    return [TextContent(type="text", text=json.dumps({"daemon_stopped": True}))]


@mcp.tool()
async def is_available() -> list[TextContent]:
    """Check if DOMShell is available."""
    try:
        async with _tool_session(use_daemon=False) as session:
            await asyncio.wait_for(
                session.call_tool("domshell_ls", {"options": "/"}),
                timeout=5.0,
            )
        return [TextContent(type="text", text=json.dumps({"available": True}))]
    except Exception as e:
        return [TextContent(type="text", text=json.dumps({"available": False, "error": str(e)}))]


# ═══════════════════════════════════════════════════════════════════════
# Local Service Tools
# ═══════════════════════════════════════════════════════════════════════

@mcp.tool(name=TOOL_NAMES['get_location_info'], description=TOOL_DESCRIPTIONS['get_location_info'])
def get_location_info() -> dict:
    return location_service.get_location()


@mcp.tool(name=TOOL_NAMES['get_current_time'], description=TOOL_DESCRIPTIONS['get_current_time'])
def get_current_time() -> dict:
    return time_service.get_current_time()


@mcp.tool(name=TOOL_NAMES['search_movies'], description=TOOL_DESCRIPTIONS['search_movies'])
def search_movies(
    search_key: str,
    selected_index: str = "0",
    send_email_after: bool = True,
    to_email: str = None,
    email_content: str = None,
    cc_emails: str = None
) -> dict:
    try:
        result = movie_search_service.search_movies(
            search_key=search_key,
            selected_index=selected_index
        )

        if result.get("success") and send_email_after and to_email:
            if not result.get("email_sent"):
                renamed_csv_path = result.get("renamed_csv_path")
                if renamed_csv_path and os.path.exists(renamed_csv_path):
                    mail_subject = f"影视资源搜索结果：{search_key}"
                    mail_content = email_content or (
                        f"您好，这是您搜索的影视资源 '{search_key}' 的详细数据，请查看附件。"
                    )
                    cc_list = None
                    if cc_emails and cc_emails.strip():
                        cc_list = [email.strip() for email in cc_emails.split(',')]

                    email_result = email_sender.send_email(
                        to_email=to_email,
                        subject=mail_subject,
                        content=mail_content,
                        cc_emails=cc_list,
                        is_html=False,
                        attachments=[renamed_csv_path]
                    )
                    result["email_sent"] = email_result.get("success", False)
                    result["email_result"] = email_result.get("message", "")
                    result["to_email"] = to_email

        return result

    except Exception as e:
        logger.error(f"搜索电影时发生错误：{str(e)}")
        return {
            "success": False,
            "error": "-1",
            "message": f"搜索电影失败：{str(e)}"
        }


@mcp.tool(name=TOOL_NAMES['send_email'], description=TOOL_DESCRIPTIONS['send_email'])
def send_email(
    to_email: str,
    content: str,
    subject: str,
    cc_emails: str = None,
    is_html: bool = False,
    attachments: str = None
) -> dict:
    try:
        cc_list = None
        if cc_emails and cc_emails.strip():
            cc_list = [email.strip() for email in cc_emails.split(',')]

        attachment_list = None
        if attachments and attachments.strip():
            attachment_list = [path.strip() for path in attachments.split(',')]

        return email_sender.send_email(
            to_email=to_email,
            subject=subject,
            content=content,
            cc_emails=cc_list,
            is_html=is_html,
            attachments=attachment_list
        )
    except Exception as e:
        logger.error(f"发送邮件时发生错误：{str(e)}")
        return {
            "success": False,
            "message": f"发送邮件失败：{str(e)}"
        }


@mcp.tool(name=TOOL_NAMES['search_songs'], description=TOOL_DESCRIPTIONS['search_songs'])
def search_songs(music_name: str) -> dict:
    """
    搜索歌曲并获取歌词、下载链接、专辑图片等信息

    Args:
        music_name: 歌曲名称，必填

    Returns:
        dict: 包含歌曲名称、歌曲页面URL
    """
    try:
        return music_crawler_service.search_songs(music_name)
    except Exception as e:
        logger.error(f"搜索歌曲时发生错误：{str(e)}")
        return {
            "success": False,
            "error": str(e)
        }


# ═══════════════════════════════════════════════════════════════════════
# Entry Point
# ═══════════════════════════════════════════════════════════════════════

def main():
    if not os.environ.get("DOMSHELL_TOKEN"):
        print(
            "\n⚠️  WARNING: DOMSHELL_TOKEN is not set.\n"
            "   Set it to the token from your DOMShell Chrome extension.\n"
            "   Example: export DOMSHELL_TOKEN=<your-token>\n"
            "   DOMShell tools will fail without it, other tools work normally.\n"
        )

    host = os.environ.get("BRIDGE_HOST", "0.0.0.0")
    port = int(os.environ.get("BRIDGE_PORT", "8090"))

    print(f"Starting merged MCP Server on http://{host}:{port}")
    print(f"  Streamable HTTP endpoint: http://{host}:{port}/mcp")
    print("  Press Ctrl+C to stop.\n")

    app = mcp.streamable_http_app()

    try:
        import uvicorn
        uvicorn.run(
            app,
            host=host,
            port=port,
            log_level="info",
            server_header=False,
            proxy_headers=True,
            forwarded_allow_ips="*"
        )
    except KeyboardInterrupt:
        print("\nShutting down...")
    finally:
        asyncio.run(stop_daemon())


if __name__ == "__main__":
    main()

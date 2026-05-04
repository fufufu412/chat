#!/usr/bin/env python3
"""
MCP 客户端测试脚本
用于连接 DOMShell 代理服务器 (http://localhost:3002/mcp)
并测试工具列表获取及工具调用
"""

import asyncio
import logging
from typing import Any, Dict

from mcp import ClientSession
from mcp.client.streamable_http import streamablehttp_client

# 配置日志
logging.basicConfig(level=logging.INFO)
logger = logging.getLogger("mcp-client")

# 代理服务器地址
PROXY_URL = "http://localhost:8090/mcp"

async def test_proxy():
    """测试代理服务器的 MCP 接口"""
    logger.info(f"Connecting to proxy server at {PROXY_URL}")

    # 使用 streamable HTTP 客户端连接
    async with streamablehttp_client(PROXY_URL) as (read_stream, write_stream, _):
        async with ClientSession(read_stream, write_stream) as session:
            # 1. 初始化会话
            logger.info("Initializing session...")
            init_result = await session.initialize()
            logger.info(f"Initialized: server info = {init_result.serverInfo}")

            # 2. 列出所有工具
            logger.info("Listing tools...")
            tools_result = await session.list_tools()
            logger.info(f"Found {len(tools_result.tools)} tool(s):")
            for tool in tools_result.tools:
                logger.info(f"  - {tool.name}: {tool.description}")

            # 3. 测试调用代理工具：调用后端的 get_location_info
            #    注意代理服务器只暴露了一个工具 domshell_proxy_tool，
            #    其参数为 name（后端工具名）和 arguments（该工具的参数）
            if tools_result.tools:
                proxy_tool_name = tools_result.tools[0].name
                logger.info(f"Testing call to '{proxy_tool_name}' with backend tool 'get_location_info'")

                # 构造调用参数
                call_args = {
                    "name": "get_location_info",   # 后端真实工具名
                    "arguments": {}                 # 该工具不需要参数
                }

                result = await session.call_tool(proxy_tool_name, arguments=call_args)
                logger.info(f"Call result: {result}")

                # 解析返回内容
                if result.content:
                    for content_item in result.content:
                        if hasattr(content_item, "text"):
                            logger.info(f"Response text: {content_item.text}")
                        else:
                            logger.info(f"Response content: {content_item}")
                else:
                    logger.warning("No content in result")

            # 4. 可选：测试调用其他后端工具，比如搜索电影
            #    需要先确认后端是否有 search_movies 工具
            #    示例：
            # call_args_2 = {
            #     "name": "search_movies",
            #     "arguments": {"search_key": "哪吒", "send_email_after": False}
            # }
            # result2 = await session.call_tool(proxy_tool_name, arguments=call_args_2)
            # logger.info(f"Search movies result: {result2}")

            logger.info("Test completed successfully")

if __name__ == "__main__":
    asyncio.run(test_proxy())
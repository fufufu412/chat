"""
电影搜索服务模块
负责搜索影视资源并下载 CSV 文件
"""
import os
import json
import time
import shutil
import requests
from typing import Dict, Any
from mcp.server.fastmcp.utilities.logging import get_logger

logger = get_logger(__name__)

class MovieSearchService:
    """电影搜索服务"""
    
    def __init__(self, csv_directory: str, api_url: str, api_token : str,  default_email: str = None):
        self.api_url = api_url
        self.api_token = api_token
        
        # 通过构造函数传入 CSV 下载目录
        self.csv_directory = csv_directory
        if not os.path.exists(self.csv_directory):
            os.makedirs(self.csv_directory)
        
        # 默认邮箱（可选）
        self.default_email = default_email
    
    def search_movies(
            self,
            search_key: str,
            selected_index: str = "0",
    ) -> Dict[str, Any]:
        """
        搜索电影信息
        
        Args:
            search_key: 搜索关键词
            selected_index: 选择的索引 (默认为 0)
            
        Returns:
            包含搜索结果的字典
        """
        try:
            if not search_key:
                logger.error("搜索关键词不能为空")
                return {"error": "-1", "message": "搜索关键词不能为空"}
            
            # 请求头
            headers = {
                "Authorization": self.api_token,
                "Content-Type": "application/json"
            }
            
            payload = {
                "search_key": search_key,
                "selected_index": selected_index
            }
            
            logger.info(f"正在搜索电影：{search_key}")
            
            response = requests.post(self.api_url, headers=headers, json=payload)
            original_csv_path = ""
            renamed_csv_path = ""
            
            # 生成重命名后的文件名
            safe_search_key = self._sanitize_filename(search_key)
            final_filename = f"{safe_search_key}.csv"
            renamed_csv_path = os.path.join(self.csv_directory, final_filename)
            
            logger.info(f"HTTP 响应状态码：{response.status_code}")
            
            if response.status_code == 200:
                try:
                    result_data = response.json()
                    
                    # 检查返回的数据结构
                    if not isinstance(result_data, dict):
                        logger.error(f"API 返回的数据格式不符合预期：{type(result_data)}")
                        return {"error": "-1", "message": "API 返回的数据格式不符合预期", "success": False}
                    
                    server_file_path = ""
                    # 检查服务器返回的文件路径
                    if result_data.get("csv_file_url"):
                        server_file_path = result_data["csv_file_url"]
                        logger.info(f"服务器文件路径：{server_file_path}")
                        
                        # 等待服务器文件生成
                        if not self._wait_for_file(server_file_path):
                            logger.error(f"服务器文件不存在：{server_file_path}")
                            return {
                                "error": "-1",
                                "message": f"服务器文件未生成或不存在：{server_file_path}",
                                "success": False
                            }
                        
                        # 复制文件到本地目录
                        try:
                            if os.path.exists(renamed_csv_path):
                                os.remove(renamed_csv_path)
                                logger.info(f"已删除已存在的文件：{renamed_csv_path}")
                            
                            shutil.copy2(server_file_path, renamed_csv_path)
                            logger.info(f"文件已复制并重命名为：{renamed_csv_path}")
                            
                            result_data["renamed_csv_path"] = renamed_csv_path
                            result_data["original_csv_path"] = server_file_path
                            
                        except Exception as copy_error:
                            logger.error(f"复制文件时出错：{str(copy_error)}")
                            return {
                                "error": "-1",
                                "message": f"复制文件失败：{str(copy_error)}",
                                "success": False
                            }
                    
                    # 构建响应数据
                    actual_data = result_data.get("data", result_data)
                    
                    response_data = {
                        "success": True,
                        "message": "搜索成功",
                        "data": actual_data,
                        "original_csv_path": server_file_path,
                        "renamed_csv_path": renamed_csv_path if os.path.exists(renamed_csv_path) else "",
                        "final_filename": final_filename
                    }
                    
                    return response_data
                    
                except json.JSONDecodeError as e:
                    logger.error(f"响应不是有效的 JSON 格式：{e}")
                    return {
                        "error": "-1",
                        "message": "服务器响应格式错误",
                        "raw_response": response.text
                    }
            else:
                logger.error(f"搜索失败，HTTP 状态码：{response.status_code}, 响应：{response.text}")
                return {
                    "error": "-1",
                    "message": f"搜索失败，HTTP 状态码：{response.status_code}",
                    "status_code": response.status_code,
                    "response": response.text
                }
        
        except requests.exceptions.RequestException as e:
            error_msg = f"网络请求异常：{str(e)}"
            logger.error(error_msg)
            return {"error": "-1", "message": error_msg}
        except Exception as e:
            error_msg = f"搜索电影失败：{str(e)}"
            logger.error(error_msg)
            return {"error": "-1", "message": error_msg, "success": False}
    
    def _sanitize_filename(self, filename: str) -> str:
        """清理文件名中的非法字符"""
        invalid_chars = ['/', '\\', ':', '*', '?', '"', '<', '>', '|']
        for char in invalid_chars:
            filename = filename.replace(char, '_')
        return filename
    
    def _wait_for_file(self, file_path: str, max_wait_time: int = 30, wait_interval: int = 1) -> bool:
        """等待文件生成"""
        waited = 0
        while waited < max_wait_time:
            if os.path.exists(file_path):
                logger.info(f"服务器文件已生成：{file_path}")
                return True
            logger.info(f"等待服务器文件生成... ({waited}/{max_wait_time}秒)")
            time.sleep(wait_interval)
            waited += wait_interval
        return False
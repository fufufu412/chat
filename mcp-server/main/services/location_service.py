"""
位置服务模块
负责获取和处理位置信息
"""
import os
import re
import subprocess
from typing import Dict, Any
from mcp.server.fastmcp.utilities.logging import get_logger

logger = get_logger(__name__)


class LocationService:
    """位置信息服务"""
    
    def __init__(self):
        self.exe_path = os.path.join(
            os.path.dirname(os.path.dirname(os.path.abspath(__file__))), 
            "location/Location.exe"
        )
    
    def get_location(self) -> Dict[str, Any]:
        """
        获取当前位置信息
        
        Returns:
            包含位置信息的字典
        """
        # 检查 exe 文件是否存在
        if not os.path.exists(self.exe_path):
            return {
                "code": -1,
                "data": f"错误：Location.exe 未找到于路径 {self.exe_path}"
            }
        
        try:
            result = subprocess.run(
                [self.exe_path],
                capture_output=True,
                text=True,
                timeout=30,
                encoding='utf-8',
                errors='replace'
            )
            
            # 构造返回结果
            output = ""
            if result.stdout:
                output += f"标准输出:\n{result.stdout}\n"
            
            if result.stderr:
                output += f"错误输出:\n{result.stderr}\n"
            
            # 解析位置信息
            if result.returncode == 0 and result.stdout:
                location_output = result.stdout.strip()
                pattern = r'(-?\d+\.\d+),(-?\d+\.\d+),ACC:(\d+)'
                match = re.search(pattern, location_output)
                
                if match:
                    latitude = float(match.group(1))
                    longitude = float(match.group(2))
                    accuracy = int(match.group(3))
                    logger.info(f"Location : latitude :{latitude}, longitude :{longitude}, accuracy :{accuracy}")
                    return {
                        "code": result.returncode,
                        "data": {
                            "latitude": latitude,
                            "longitude": longitude,
                            "accuracy": accuracy,
                            "raw_output": location_output
                        }
                    }
                else:
                    return {
                        "code": result.returncode,
                        "data": {
                            "raw_output": location_output
                        }
                    }
            else:
                return {
                    "code": result.returncode,
                    "data": output if output else "执行成功，无输出内容"
                }
        
        except subprocess.TimeoutExpired:
            return {
                "code": -2,
                "data": "错误：Location.exe 执行超时"
            }
        except Exception as e:
            return {
                "code": -3,
                "data": f"错误：运行 Location.exe 时发生异常 - {str(e)}"
            }

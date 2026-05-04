"""
时间服务模块
负责获取和处理时间信息
"""
from datetime import datetime
from typing import Dict, Any
from mcp.server.fastmcp.utilities.logging import get_logger

logger = get_logger(__name__)


class TimeService:
    """时间信息服务"""
    
    @staticmethod
    def get_current_time() -> Dict[str, Any]:
        """
        获取当前时间信息，包含星期
        
        Returns:
            包含时间信息的字典
        """
        current_time = datetime.now()
        
        # 格式化输出，包含星期几
        time_str = current_time.strftime("%Y-%m-%d %H:%M:%S %A")
        
        # 中文星期
        week_days = ["星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日"]
        chinese_week = week_days[current_time.weekday()]
        
        # 完整输出
        full_output = f"{time_str} ({chinese_week})"
        
        logger.info(f"Now time is: {full_output}")
        
        return {
            "code": 1,
            "data": {
                "time_str": time_str,  # 原始格式
                "week_day_en": current_time.strftime("%A"),  # 英文星期
                "week_day_cn": chinese_week,  # 中文星期
                "full_output": full_output  # 完整输出
            }
        }

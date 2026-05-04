from datetime import datetime
from typing import Dict, Any
from main.daemon.data_factory.dataProcessor import DataProcessor


class TemperatureProcessor(DataProcessor):
    """温度数据处理器 - 处理单独的温度数据"""

    def can_handle(self, data_type: str, data: Dict) -> bool:
        """判断是否能处理温度数据"""
        # 处理 temp 或 temperature 主题
        if data_type in ['temp', 'temperature']:
            return True
        # 处理包含 temperature 字段的数据
        if 'temperature' in data:
            return True
        return False

    def process(self, data: Dict, data_type: str) -> Dict[str, Any]:
        """处理温度数据"""
        result = {
            "device_id": data.get('device_id', 'N/A'),
            'timestamp': data.get('timestamp', datetime.now().strftime('%Y-%m-%d %H:%M:%S')),
            'data_type': 'temperature'
        }

        # 从 data 字段获取值（您的数据格式）
        if 'data' in data:
            result['temperature'] = float(data.get('data', 0))
        # 从 temperature 字段获取值
        elif 'temperature' in data:
            result['temperature'] = float(data.get('temperature', 0))
        # 从 value 字段获取值
        elif 'value' in data:
            result['temperature'] = float(data.get('value', 0))
        # 尝试其他可能的字段
        else:
            # 找第一个数值字段
            for key, value in data.items():
                if isinstance(value, (int, float)) and key not in ['timestamp', 'time']:
                    result['temperature'] = float(value)
                    break
            else:
                result['temperature'] = 0

        return result

    def get_log_format(self, data: Dict[str, Any]) -> str:
        """获取温度日志格式"""
        timestamp = data.get('timestamp', 'N/A')
        temperature = data.get('temperature', 'N/A')
        return f"[{timestamp}] | 温度：{temperature}°C"

    @property
    def processor_name(self) -> str:
        return "温度处理器"
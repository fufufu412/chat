from datetime import datetime
from typing import Dict, Any
from main.daemon.data_factory.dataProcessor import DataProcessor


class HumidityProcessor(DataProcessor):
    """湿度数据处理器 - 处理单独的湿度数据"""

    def can_handle(self, data_type: str, data: Dict) -> bool:
        """判断是否能处理湿度数据"""
        # 处理 humi 或 humidity 主题
        if data_type in ['humi', 'humidity']:
            return True
        # 处理包含 humidity 字段的数据
        if 'humidity' in data:
            return True
        return False

    def process(self, data: Dict, data_type: str) -> Dict[str, Any]:
        """处理湿度数据"""
        result = {
            "device_id": data.get('device_id', 'N/A'),
            'timestamp': data.get('timestamp', datetime.now().strftime('%Y-%m-%d %H:%M:%S')),
            'data_type': 'humidity'
        }

        # 从 data 字段获取值（您的数据格式）
        if 'data' in data:
            result['humidity'] = float(data.get('data', 0))
        # 从 humidity 字段获取值
        elif 'humidity' in data:
            result['humidity'] = float(data.get('humidity', 0))
        # 从 value 字段获取值
        elif 'value' in data:
            result['humidity'] = float(data.get('value', 0))
        # 尝试其他可能的字段
        else:
            # 找第一个数值字段
            for key, value in data.items():
                if isinstance(value, (int, float)) and key not in ['timestamp', 'time']:
                    result['humidity'] = float(value)
                    break
            else:
                result['humidity'] = 0

        return result

    def get_log_format(self, data: Dict[str, Any]) -> str:
        """获取湿度日志格式"""
        timestamp = data.get('timestamp', 'N/A')
        humidity = data.get('humidity', 'N/A')
        return f"[{timestamp}] | 湿度：{humidity}%RH"

    @property
    def processor_name(self) -> str:
        return "湿度处理器"
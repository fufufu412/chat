from datetime import datetime
from typing import Dict, Any
from main.daemon.data_factory.dataProcessor import DataProcessor

class AirQualityProcessor(DataProcessor):
    """空气质量数据处理器（示例）"""

    def can_handle(self, data_type: str, data: Dict) -> bool:
        """判断是否能处理空气质量数据"""
        # 处理空气质量相关主题
        if data_type in ['pm25', 'pm10', 'co2', 'voc'] and 'value' in data:
            return True
        # 处理组合的空气质量数据
        if 'pm25' in data or 'pm10' in data or 'co2' in data:
            return True
        return False

    def process(self, data: Dict, data_type: str) -> Dict[str, Any]:
        """处理空气质量数据"""
        result = {
            "device_id": data.get('device_id', 'N/A'),
            'timestamp': data.get('timestamp', datetime.now().strftime('%Y-%m-%d %H:%M:%S')),
            'data_type': 'air_quality'
        }

        # 处理单独的空气质量指标
        if data_type in ['pm25', 'pm10', 'co2', 'voc'] and 'value' in data:
            result[data_type] = data.get('value')

        # 处理组合的空气质量数据
        else:
            for key in ['pm25', 'pm10', 'co2', 'voc']:
                if key in data:
                    result[key] = data.get(key)

        return result

    def get_log_format(self, data: Dict[str, Any]) -> str:
        """获取空气质量日志格式"""
        log_parts = [f"[{data.get('timestamp', 'N/A')}]"]

        if 'pm25' in data:
            log_parts.append(f"PM2.5：{data['pm25']}µg/m³")
        if 'pm10' in data:
            log_parts.append(f"PM10：{data['pm10']}µg/m³")
        if 'co2' in data:
            log_parts.append(f"CO2：{data['co2']}ppm")
        if 'voc' in data:
            log_parts.append(f"VOC：{data['voc']}ppb")

        return " | ".join(log_parts)

    @property
    def processor_name(self) -> str:
        return "空气质量处理器"
from enum import Enum

class DataType(Enum):
    """数据类型枚举"""
    TEMPERATURE = "temperature"
    HUMIDITY = "humidity"
    TEMPERATURE_HUMIDITY = "temperature_humidity"
    PM25 = "pm25"
    CO2 = "co2"
    TVOC = "tvoc"
    LIGHT = "light"
    NOISE = "noise"
    PRESSURE = "pressure"
    UNKNOWN = "unknown"

    @classmethod
    def from_mqtt_topic(cls, topic_type: str) -> str:
        """将MQTT主题类型转换为标准数据类型"""
        mapping = {
            'temp': 'temperature',
            'temperature': 'temperature',
            'humi': 'humidity',
            'humidity': 'humidity',
            'pm25': 'pm25',
            'pm2.5': 'pm25',
            'co2': 'co2',
            'tvoc': 'tvoc',
            'light': 'light',
            'noise': 'noise',
            'pressure': 'pressure'
        }
        return mapping.get(topic_type.lower(), topic_type)
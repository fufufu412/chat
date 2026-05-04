from typing import Dict, Optional, List
from main.daemon.data_factory.dataProcessor import DataProcessor
from mcp.server.fastmcp.utilities.logging import get_logger
from main.daemon.data_factory.airQualityProcessor import AirQualityProcessor
from main.daemon.data_factory.temperatureProcessor import TemperatureProcessor
from main.daemon.data_factory.humidity_processor import HumidityProcessor

# 配置日志
logger = get_logger(__name__)


class DataProcessorFactory:
    """数据处理器工厂类"""

    _processors: List[DataProcessor] = []

    @classmethod
    def register_processor(cls, processor: DataProcessor):
        """注册处理器"""
        cls._processors.append(processor)
        logger.info(f"已注册处理器: {processor.processor_name}")

    @classmethod
    def get_processor(cls, data_type: str, data: Dict) -> Optional[DataProcessor]:
        """获取能处理该数据的处理器"""
        for processor in cls._processors:
            if processor.can_handle(data_type, data):
                return processor
        return None

    @classmethod
    def initialize_default_processors(cls):
        """初始化默认处理器"""
        # 清空现有处理器
        cls._processors.clear()
        # 注册默认处理器
        cls.register_processor(TemperatureProcessor())
        cls.register_processor(HumidityProcessor())
        cls.register_processor(AirQualityProcessor())
        logger.info(f"已初始化 {len(cls._processors)} 个默认数据处理器")

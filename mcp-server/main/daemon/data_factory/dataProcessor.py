from typing import Dict, Any
from abc import ABC, abstractmethod


class DataProcessor(ABC):
    """数据处理器抽象基类"""

    @abstractmethod
    def can_handle(self, data_type: str, data: Dict) -> bool:
        """判断是否能处理该类型的数据"""
        pass

    @abstractmethod
    def process(self, data: Dict, data_type: str) -> Dict[str, Any]:
        """处理数据，返回标准化的数据字典"""
        pass

    @abstractmethod
    def get_log_format(self, data: Dict[str, Any]) -> str:
        """获取日志格式"""
        pass

    @property
    @abstractmethod
    def processor_name(self) -> str:
        """处理器名称"""
        pass
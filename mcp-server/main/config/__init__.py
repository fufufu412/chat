"""
配置管理模块
负责加载和管理应用程序配置
"""
import os
import yaml
from typing import Dict, Any, Optional


class ConfigManager:
    """配置管理器单例"""
    
    _instance: Optional['ConfigManager'] = None
    _config: Dict[str, Any] = {}
    
    def __new__(cls) -> 'ConfigManager':
        if cls._instance is None:
            cls._instance = super().__new__(cls)
        return cls._instance
    
    def __init__(self):
        if not self._config:
            self.load_config()
    
    def load_config(self, config_path: str = None) -> Dict[str, Any]:
        """
        加载 YAML 配置文件
        
        Args:
            config_path: 配置文件路径，默认为当前目录的 config.yaml
            
        Returns:
            配置字典
        """
        if config_path is None:
            current_dir = os.path.dirname(os.path.abspath(__file__))
            config_path = os.path.join(current_dir, 'config.yaml')
        
        try:
            with open(config_path, 'r', encoding='utf-8') as file:
                self._config = yaml.safe_load(file)
            return self._config
        except FileNotFoundError:
            print(f"配置文件 {config_path} 未找到")
            return {}
        except yaml.YAMLError as e:
            print(f"YAML 解析错误：{e}")
            return {}
    
    def get(self, *keys, default=None) -> Any:
        """
        获取嵌套配置值
        
        Args:
            *keys: 键路径，例如 get('user', 'QQ_Mail')
            default: 默认值
            
        Returns:
            配置值
        """
        value = self._config
        for key in keys:
            if isinstance(value, dict) and key in value:
                value = value[key]
            else:
                return default
        return value
    
    @property
    def config(self) -> Dict[str, Any]:
        """获取完整配置字典"""
        return self._config


# 全局配置实例
config_manager = ConfigManager()


def get_config(*keys, default=None) -> Any:
    """便捷函数获取配置值"""
    return config_manager.get(*keys, default=default)

import logging
import redis
import json
from typing import Dict, Any, Optional
from main.config import get_config
from main.utils.init_logger import setup_logging

setup_logging()
logger = logging.getLogger(__name__)

data_prefix = get_config("application", "redis", "prefix", "data") or "device:data:"
status_prefix = get_config("application", "redis", "prefix", "status") or "device:status:"

def get_device_status_key(device_id: str, prefix: str) -> str:
    return f"{prefix}{device_id}"

def get_device_data_key(prefix: str, room_id: str, data_type: str, device_id: str) -> str:
    return f"{prefix}{room_id}:{data_type}:{device_id}"

class RedisClient:
    """Redis 客户端（单例模式）"""
    _instance = None
    _client = None
    redis_config = {}

    def __new__(cls):
        if cls._instance is None:
            cls._instance = super().__new__(cls)
            # 从 YAML 配置读取参数
            cls.redis_config = get_config("application", "redis")
            try:
                cls._client = redis.Redis(
                    host=cls.redis_config["host"],
                    port=cls.redis_config["port"],
                    password=cls.redis_config["password"] or None,
                    db=cls.redis_config["db"],
                    socket_timeout=cls.redis_config.get("timeout", 5),
                    decode_responses=True  # 自动解码为字符串
                )
                # 测试连接
                cls._client.ping()
                logger.info("Redis 连接成功")
            except Exception as e:
                logger.error(f"Redis 连接异常：{str(e)}")
                raise RuntimeError(f"Redis 连接失败：{str(e)}")
        return cls._instance

    def set_device_status(self, device_id: str, status: Dict[str, Any]) -> bool:
        """设置设备状态到 Redis"""
        try:
            key = get_device_status_key(device_id, status_prefix)
            expire = get_config("business", "redis_expire") or 86400
            # 序列化并设置过期时间
            self._client.setex(
                key,
                expire,
                json.dumps(status, ensure_ascii=False)
            )
            return True
        except Exception as e:
            logger.error(f"Redis设置设备状态失败：{device_id} → {str(e)}")
            return False

    def get_device_status(self, device_id: str) -> Optional[Dict[str, Any]]:
        """获取设备状态"""
        try:
            key = get_device_status_key(device_id, status_prefix)
            data = self._client.get(key)
            return json.loads(data) if data else None
        except Exception as e:
            logger.error(f"Redis获取设备状态失败：{device_id} → {str(e)}")
            return None

    def delete_device_status(self, device_id: str) -> bool:
        """删除设备状态"""
        try:
            key = self._client.delete(get_device_status_key(device_id, status_prefix))
            return key > 0
        except Exception as e:
            logger.error(f"Redis删除设备状态失败：{device_id} → {str(e)}")
            return False

    def get_all_online_clients(self) -> list:
        """获取所有在线设备 ID（模糊查询）"""
        try:
            pattern = f"{status_prefix}*"
            keys = self._client.keys(f"{pattern}*")
            logger.info(f"Redis 获取在线设备：{keys}")
            return [key.replace(status_prefix, "") for key in keys]
        except Exception as e:
            logger.error(f"Redis 获取在线设备失败：{str(e)}")
            return []
        
    def get_all_online_devices(self) -> list:
        """获取所有在线设备的完整信息"""
        try:
            devices = []
            client_ids = self.get_all_online_clients()
                
            for client_id in client_ids:
                status_data = self.get_device_status(client_id)
                if status_data:
                    devices.append({
                        "client_id": client_id,
                        **status_data
                    })
                
            return devices
        except Exception as e:
            logger.error(f"Redis 获取所有在线设备信息失败：{str(e)}")
            return []

    def record_room_sensor_data(self,room_id: str, data_type: str, device_id: str, data: Dict[str, Any]) -> bool:
        """记录设备数据到 Redis"""
        try:
            key = get_device_data_key(data_prefix, room_id, data_type, device_id)
            expire = get_config("business", "redis_sensor_data_expire") or 60
            # 序列化并设置过期时间
            self._client.setex(
                key,
                expire,
                json.dumps(data, ensure_ascii=False)
            )
            return True
        except Exception as e:
            logger.error(f"Redis记录设备数据失败：{room_id} → {str(e)}")
            return False

    def get_room_sensor_data(self,room_id: str, data_type: str) -> Optional[Dict[str, Any]]:
        """获取设备数据"""
        try:
            key = get_device_data_key(data_prefix, room_id, data_type,"")
            keys = self._client.keys(f"{key}*")
            data = []
            for key in keys:
                data.append(json.loads(self._client.get(key)))
            return data if data else None
        except Exception as e:
            logger.error(f"Redis获取设备数据失败：{room_id} → {str(e)}")


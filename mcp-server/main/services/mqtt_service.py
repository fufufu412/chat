import json
import paho.mqtt.client as mqtt
from typing import List, Dict, Any
from datetime import datetime

from mcp.server.fastmcp.utilities.logging import get_logger

# 配置日志
logger = get_logger(__name__)


# MQTT服务类
class MQTTService:
    def __init__(self, broker_host: str = "localhost", broker_port: int = 1883,
                 username: str = None, password: str = None, client_id: str = None):
        """
        初始化MQTT服务

        Args:
            broker_host: MQTT代理服务器地址
            broker_port: MQTT代理服务器端口
            username: 用户名（如果需要认证）
            password: 密码（如果需要认证）
            client_id: 客户端ID
        """
        self.broker_host = broker_host
        self.broker_port = broker_port
        self.username = username
        self.password = password
        self.client_id = client_id or f"mqtt-publisher-{datetime.now().timestamp()}"

        # 创建MQTT客户端
        self.client = mqtt.Client(client_id=self.client_id)

        # 设置认证信息
        if username and password:
            self.client.username_pw_set(username, password)

        # 设置回调函数
        self.client.on_connect = self._on_connect
        self.client.on_disconnect = self._on_disconnect
        self.client.on_publish = self._on_publish

        self.is_connected = False
        self.publish_results = []

    def _on_connect(self, client, userdata, flags, rc, properties=None):
        """连接回调

        Args:
            client: MQTT 客户端实例
            userdata: 用户数据
            flags: 连接标志
            rc: 返回码 (0 表示成功)
            properties: MQTT 5.0 属性 (可选)
        """
        if rc == 0:
            self.is_connected = True
            logger.info(f"成功连接到 MQTT 代理 {self.broker_host}:{self.broker_port}")
            # 可以在这里订阅默认主题
            # self.client.subscribe("test")
        else:
            self.is_connected = False
            logger.error(f"连接失败，返回码：{rc}")
            # 连接失败的可能原因：
            if rc == 1:  # 连接拒绝 - 协议版本错误
                logger.error("连接拒绝：协议版本错误")
            elif rc == 2:  # 连接拒绝 - 标识符被拒绝
                logger.error("连接拒绝：客户端 ID 被拒绝")
            elif rc == 3:  # 连接拒绝 - 服务器不可用
                logger.error("连接拒绝：服务器不可用")
            elif rc == 4:  # 连接拒绝 - 用户名或密码错误
                logger.error("连接拒绝：用户名或密码错误")
            elif rc == 5:  # 连接拒绝 - 未授权
                logger.error("连接拒绝：未授权")

    def _on_disconnect(self, client, userdata, rc, properties=None):
        """断开连接回调

        Args:
            client: MQTT 客户端实例
            userdata: 用户数据
            rc: 返回码
            properties: MQTT 5.0 属性 (可选)
        """
        self.is_connected = False
        logger.info("已断开 MQTT 连接")

    def _on_publish(self, client, userdata, mid):
        """发布消息回调

        Args:
            client: MQTT 客户端实例
            userdata: 用户数据
            mid: 消息 ID
        """
        logger.info(f"消息发布成功，消息 ID：{mid}")
        self.publish_results.append({"mid": mid, "timestamp": datetime.now().isoformat()})

    def connect(self) -> bool:
        """连接到MQTT代理"""
        try:
            self.client.connect(self.broker_host, self.broker_port, 60)
            self.client.loop_start()
            return True
        except Exception as e:
            logger.error(f"连接MQTT代理失败：{str(e)}")
            return False

    def disconnect(self):
        """断开MQTT连接"""
        self.client.loop_stop()
        self.client.disconnect()

    def publish(self, topic: str, payload: Any, qos: int = 0, retain: bool = False) -> Dict:
        """
        发布MQTT消息

        Args:
            topic: 主题
            payload: 消息内容
            qos: 服务质量等级 (0, 1, 2)
            retain: 是否保留消息

        Returns:
            发布结果字典
        """
        try:
            # 确保连接
            if not self.is_connected:
                if not self.connect():
                    return {
                        "success": False,
                        "message": "无法连接到MQTT代理"
                    }

            # 处理消息负载
            if isinstance(payload, (dict, list)):
                payload_str = json.dumps(payload, ensure_ascii=False)
            else:
                payload_str = str(payload)

            # 发布消息
            result = self.client.publish(topic, payload_str, qos=qos, retain=retain)

            if result.rc == mqtt.MQTT_ERR_SUCCESS:
                logger.info(f"已发布消息：{payload_str}")
                return {
                    "success": True,
                    "message": "消息发布成功",
                    "topic": topic,
                    "payload": payload_str,
                    "qos": qos,
                    "retain": retain,
                    "mid": result.mid,
                    "timestamp": datetime.now().isoformat()
                }
            else:
                logger.error(f"消息发布失败，错误码：{result.rc}")
                return {
                    "success": False,
                    "message": f"消息发布失败，错误码：{result.rc}",
                    "topic": topic
                }

        except Exception as e:
            logger.error(f"发布MQTT消息时发生错误：{str(e)}")
            return {
                "success": False,
                "message": f"发布失败：{str(e)}"
            }

    def publish_multiple(self, messages: List[Dict]) -> List[Dict]:
        """
        批量发布多条MQTT消息

        Args:
            messages: 消息列表，每条包含 topic, payload, qos, retain

        Returns:
            发布结果列表
        """
        results = []
        for msg in messages:
            result = self.publish(
                topic=msg.get("topic"),
                payload=msg.get("payload"),
                qos=msg.get("qos", 0),
                retain=msg.get("retain", False)
            )
            results.append(result)
        return results

    def subscribe(self, topic: str, qos: int = 0) -> Dict:
        """
        订阅主题

        Args:
            topic: 要订阅的主题
            qos: 服务质量等级

        Returns:
            订阅结果
        """
        try:
            if not self.is_connected:
                if not self.connect():
                    return {
                        "success": False,
                        "message": "无法连接到MQTT代理"
                    }

            result = self.client.subscribe(topic, qos)

            if result[0] == mqtt.MQTT_ERR_SUCCESS:
                return {
                    "success": True,
                    "message": f"成功订阅主题：{topic}",
                    "topic": topic,
                    "qos": qos
                }
            else:
                return {
                    "success": False,
                    "message": f"订阅失败，错误码：{result[0]}",
                    "topic": topic
                }

        except Exception as e:
            logger.error(f"订阅主题时发生错误：{str(e)}")
            return {
                "success": False,
                "message": f"订阅失败：{str(e)}"
            }
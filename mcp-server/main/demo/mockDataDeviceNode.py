import json
import logging
import time
import threading
import paho.mqtt.client as mqtt
from datetime import datetime

from main.utils.init_logger import setup_logging

MQTT_CONFIG = {
    "broker_host": "127.0.0.1",
    "broker_port": 1883,
    "username": "xiaozhismart",
    "password": "xiaozhi",
    "status_topic": "device/+/status",
    "data_topic": "device/+/data"
}

TEST_DEVICE = {
    "client_id": "bedroom_node",
    "device_type": "data",
    "status_topic": f"device/bedroom_node/status",
    "data_topic": f"data/101/temp"
}

setup_logging()
logger = logging.getLogger(__name__)


class MockDeviceNode:
    def __init__(self, device_config):
        self.device_id = device_config["client_id"]
        self.device_type = device_config["device_type"]
        self.status_topic = device_config["status_topic"]
        self.data_topic = device_config["data_topic"]

        self.client = mqtt.Client(
            client_id=self.device_id,
            protocol=mqtt.MQTTv311
        )
        self.client.username_pw_set(MQTT_CONFIG["username"], MQTT_CONFIG["password"])

        # 设置LWT遗愿消息
        self.client.will_set(
            self.status_topic,
            payload=json.dumps({
                "client_id": self.device_id,
                "status": "offline",
                "nodeType": self.device_type,
                "timestamp": datetime.now().isoformat(),
                "type": "abnormal_disconnect"
            }),
            qos=1,
            retain=True
        )

        self.client.on_connect = self._on_connect
        self.is_running = False

    def _on_connect(self, client, userdata, flags, rc, properties=None):  # 适配v2回调
        if rc == 0:
            self.is_running = True
            logger.info(f"\n[{self.device_id}] 连接MQTT服务器成功")
            self._publish_status("online")
        else:
            logger.info(f"[{self.device_id}] 连接失败，错误码：{rc}")

    def _publish_status(self, status):
        payload = {
            "client_id": self.device_id,
            "status": status,
            "nodeType": self.device_type,
            "timestamp": datetime.now().isoformat(),
            "type": "normal_connect" if status == "online" else "normal_disconnect"
        }
        self.client.publish(self.status_topic, json.dumps(payload), qos=1, retain=True)
        logger.info(f"[{self.device_id}] 发布状态：{status} → {self.status_topic}")
    
    def _heartbeat_loop(self):
        """每 60 秒发送一次心跳消息，保持设备在线状态"""
        heartbeat_count = 0
        while self.is_running:
            time.sleep(60)  # 等待 60 秒
            if self.is_running:
                heartbeat_count += 1
                payload = {
                    "client_id": self.device_id,
                    "status": "online",
                    "nodeType": "data",
                    "timestamp":  time.strftime("%Y-%m-%d %H:%M:%S"),
                    "type": "heartbeat",
                    "heartbeat_count": heartbeat_count
                }
                self.client.publish(self.status_topic, json.dumps(payload), qos=1, retain=False)
                logger.info(f"[{self.device_id}] 发送心跳消息：{payload}")
                logger.info(f"[{self.device_id}] 心跳 #{heartbeat_count} - 在线状态 → {self.status_topic}")

    def publish_sensor_data(self):
        while self.is_running:
            temp = 25.0 + (time.time() % 5) / 10
            payload = {
                "device_id": self.device_id,
                "value": round(temp, 1),
                "timestamp": time.strftime("%Y-%m-%d %H:%M:%S")
            }
            self.client.publish(self.data_topic, json.dumps(payload), qos=0)
            logger.info(f"[{self.device_id}] 上传数据：{payload} → {self.data_topic}")
            time.sleep(5)

    def start(self):
        try:
            self.client.connect(MQTT_CONFIG["broker_host"], MQTT_CONFIG["broker_port"], 60)
            self.client.loop_start()
    
            # 等待连接完成
            time.sleep(1)
    
            if self.is_running:
                # 启动传感器数据发布线程
                data_thread = threading.Thread(target=self.publish_sensor_data, daemon=True)
                data_thread.start()
                    
                # 启动心跳线程（每 60 秒发送在线状态）
                heartbeat_thread = threading.Thread(target=self._heartbeat_loop, daemon=True)
                heartbeat_thread.start()
                print(f"[{self.device_id}] 心跳线程已启动，每 60 秒发送一次在线状态")
    
                while self.is_running:
                    time.sleep(1)
            else:
                print(f"[{self.device_id}] 连接 MQTT 失败，请检查服务器是否启动")
        except KeyboardInterrupt:
            print(f"\n[{self.device_id}] 收到停止信号")
            self._publish_status("offline")
            self.is_running = False
            self.client.loop_stop()
            self.client.disconnect()
        except Exception as e:
            print(f"[{self.device_id}] 运行异常：{str(e)}")

if __name__ == "__main__":
    device = MockDeviceNode(TEST_DEVICE)
    device.start()
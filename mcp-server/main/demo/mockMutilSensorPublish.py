from main.services.mqtt_service import MQTTService
from main.config import get_config
import time
import random
import json
import threading


class SmoothDataGenerator:
    """平滑数据生成器"""

    def __init__(self, initial_temp=25.0, initial_humidity=55.0):
        self.current_temp = initial_temp
        self.current_humidity = initial_humidity
        self.target_temp = initial_temp
        self.target_humidity = initial_humidity
        self.temp_change_rate = 0.5  # 最大温度变化速率 (°C/步)
        self.humidity_change_rate = 2.0  # 最大湿度变化速率 (%RH/步)

    def generate_temperature(self):
        """生成平滑变化的温度"""
        # 20%的概率改变目标温度
        if random.random() < 0.2:
            # 新目标在当前值附近波动（±3°C）
            self.target_temp = self.current_temp + random.uniform(-3.0, 3.0)
            # 限制在合理范围内
            self.target_temp = max(15.0, min(35.0, self.target_temp))

        # 向目标温度平滑移动
        diff = self.target_temp - self.current_temp
        if abs(diff) > self.temp_change_rate:
            self.current_temp += self.temp_change_rate * (1 if diff > 0 else -1)
        else:
            self.current_temp = self.target_temp

        return round(self.current_temp, 2)

    def generate_humidity(self):
        """生成平滑变化的湿度"""
        # 20%的概率改变目标湿度
        if random.random() < 0.2:
            # 新目标在当前值附近波动（±5%RH）
            self.target_humidity = self.current_humidity + random.uniform(-5.0, 5.0)
            # 限制在合理范围内
            self.target_humidity = max(30.0, min(80.0, self.target_humidity))

        # 向目标湿度平滑移动
        diff = self.target_humidity - self.current_humidity
        if abs(diff) > self.humidity_change_rate:
            self.current_humidity += self.humidity_change_rate * (1 if diff > 0 else -1)
        else:
            self.current_humidity = self.target_humidity

        return round(self.current_humidity, 2)


class RoomSimulator:
    """房间模拟器"""

    def __init__(self, room_id: str, mqtt_service: MQTTService):
        self.room_id = room_id
        self.mqtt_service = mqtt_service
        self.generator = SmoothDataGenerator(
            initial_temp=random.uniform(20, 30),
            initial_humidity=random.uniform(40, 70)
        )
        self.count = 0
        self.running = False

    def start(self):
        """开始模拟"""
        self.running = True
        thread = threading.Thread(target=self._run, daemon=True)
        thread.start()

    def _run(self):
        """运行循环"""
        temp_topic = f"data/{self.room_id}/temp"
        humidity_topic = f"data/{self.room_id}/humi"

        while self.running:
            try:
                # 生成平滑变化的温湿度数据
                temperature = self.generator.generate_temperature()
                humidity = self.generator.generate_humidity()

                # 构建 JSON 消息（使用您的模拟器格式）
                timestamp = time.strftime("%Y-%m-%d %H:%M:%S")

                temp_message = {
                    "device_id": "bedroom_node",
                    "data": temperature,
                    "timestamp": timestamp
                }

                humidity_message = {
                    "device_id": "bedroom_node",
                    "data": humidity,
                    "timestamp": timestamp
                }

                # 发布温度
                temp_payload = json.dumps(temp_message, ensure_ascii=False)
                temp_result = self.mqtt_service.publish(temp_topic, temp_payload, qos=1)

                # 发布湿度
                humi_payload = json.dumps(humidity_message, ensure_ascii=False)
                humi_result = self.mqtt_service.publish(humidity_topic, humi_payload, qos=1)

                self.count += 1

                # 显示发送结果
                if temp_result.get("success") and humi_result.get("success"):
                    print(f"[房间{self.room_id}] #{self.count} ✓ 温度：{temperature:>5}°C, 湿度：{humidity:>5}%RH")
                else:
                    print(f"[房间{self.room_id}] #{self.count} ✗ 发送失败")

            except Exception as e:
                print(f"[房间{self.room_id}] 错误：{e}")

            # 等待30秒
            time.sleep(30)

    def stop(self):
        """停止模拟"""
        self.running = False


def main():
    """主函数"""
    print("=" * 60)
    print("🌡️ 温湿度数据模拟器（多房间版）")
    print("=" * 60)

    # 初始化 MQTT 服务
    mqtt_service = MQTTService(
        broker_host=get_config('application', 'mqtt', 'broker_host'),
        broker_port=get_config('application', 'mqtt', 'broker_port'),
        username=get_config('application', 'mqtt', 'username'),
        password=get_config('application', 'mqtt', 'password'),
        client_id="temp-humidity-simulator-multi"
    )

    # 连接 MQTT
    print(f"\n正在连接 MQTT 服务器...")
    if not mqtt_service.connect():
        print("✗ MQTT 连接失败，退出程序")
        return

    # 等待连接建立
    time.sleep(0.5)

    if not mqtt_service.is_connected:
        print("✗ MQTT 连接失败")
        return

    print("✓ MQTT 已连接")
    print(f"📤 将每 30 秒发布一次温湿度数据")
    print(f"📈 数据将平滑变化，避免剧烈抖动")
    print(f"按 Ctrl+C 停止发布\n")

    # 创建多个房间模拟器
    room_ids = ['101', '102', '103']
    simulators = []

    for room_id in room_ids:
        simulator = RoomSimulator(room_id, mqtt_service)
        simulator.start()
        simulators.append(simulator)
        print(f"✓ 房间 {room_id} 模拟器已启动")

    try:
        # 主线程保持运行
        while True:
            time.sleep(1)
    except KeyboardInterrupt:
        print("\n\n⚠️  用户中断，正在停止所有模拟器...")
        for simulator in simulators:
            simulator.stop()
    finally:
        # 断开连接
        mqtt_service.disconnect()
        print("✓ 已断开 MQTT 连接")


if __name__ == "__main__":
    main()
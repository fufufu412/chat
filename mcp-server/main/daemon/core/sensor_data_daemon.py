import json
import logging
import time
import threading
import os
from datetime import datetime

from main.config import get_config
from main.daemon.data_factory.dataProcessorFactory import DataProcessorFactory
from main.daemon.data_factory.dataType import DataType
from main.services.mqtt_service import MQTTService
from typing import Dict, Optional, List, Any
from main.daemon.data_factory.dataProcessor import DataProcessor
from main.utils.init_logger import setup_logging
from main.storage.influx_client import InfluxdbClient
from main.storage.redis_client import RedisClient

setup_logging()
logger = logging.getLogger(__name__)

sensor_daemons: Dict[str, 'SensorDataDaemon'] = {}

class SensorDataDaemon:
    def __init__(self, room_id: str, dir_path: str, topic: str,
                 max_lines: int, data_timeout: int, processors: List[DataProcessor] = None):
        """
        初始化传感器数据守护进程

        Args:
            room_id: 房间 ID
            dir_path: 数据存储目录（用于其他用途，如备份）
            topic: MQTT 订阅主题
            max_lines: 默认最大行数限制（保留用于未来扩展）
            data_timeout: 数据超时时间（秒）
            processors: 使用的处理器列表（可选）
        """
        self.room_id = str(room_id)
        self.dir_path = dir_path
        self.topic = topic
        self.default_max_lines = max_lines
        self.data_timeout = data_timeout

        # 状态变量
        self.message_count = 0
        self.last_data_time: Optional[datetime] = None
        self.warning_sent = False
        self.daemon_start_time: Optional[datetime] = None
        self.running = False

        # 线程锁
        self.warning_lock = threading.Lock()

        # 创建数据目录
        current_dir = os.path.dirname(os.path.abspath(__file__))
        if os.path.isabs(dir_path):
            self.data_dir = dir_path
        else:
            self.data_dir = os.path.join(current_dir, dir_path)
        os.makedirs(self.data_dir, exist_ok=True)

        # 房间专用日志记录器
        self.room_logger = logging.getLogger(f"{__name__}.room_{room_id}")

        self.data_cache: Dict[str, Any] = {}  # 保留为空，可能用于其他用途

        # 处理器列表
        self.processors = processors or []
        if not self.processors:
            DataProcessorFactory.initialize_default_processors()
            self.processors = DataProcessorFactory._processors

        # MQTT 客户端
        self.mqtt_client = None
        
        # 记录订阅的主题
        self.subscribed_topics = []
        
        # InfluxDB客户端
        self.influx_client = None
        self.write_to_influxdb = True

        # Redis客户端
        self.redis_client = None
        
        # 添加调试信息
        self.room_logger.info(f"初始化完成，InfluxDB 写入：{'启用' if self.write_to_influxdb else '禁用'}")

    def check_data_timeout(self):
        """检查数据是否超时，并发出警告"""
        now = datetime.now()

        if self.last_data_time is None:
            if self.daemon_start_time:
                elapsed = (now - self.daemon_start_time).total_seconds()
                with self.warning_lock:
                    if elapsed > self.data_timeout and not self.warning_sent:
                        self.room_logger.error(
                            f"【房间{self.room_id}】警告：服务已启动 {elapsed:.0f} 秒，但从未接收到传感器数据！")
                        self.warning_sent = True
            return

        time_diff = (now - self.last_data_time).total_seconds()

        with self.warning_lock:
            if time_diff > self.data_timeout:
                if not self.warning_sent:
                    self.room_logger.error(f"【房间{self.room_id}】警告：已超过 {self.data_timeout} 秒未接收到传感器数据！")
                    self.warning_sent = True
            elif time_diff <= self.data_timeout and self.warning_sent:
                self.room_logger.info(f"【房间{self.room_id}】数据已恢复接收，重置警告标志")
                self.warning_sent = False

    def process_data(self, data_type: str, raw_data: Dict) -> Optional[Dict[str, Any]]:
        """使用工厂模式处理数据"""
        # 转换数据类型
        standard_data_type = DataType.from_mqtt_topic(data_type)
        self.room_logger.debug(f"原始数据类型: {data_type} -> 标准类型: {standard_data_type}")

        # 获取合适的处理器
        processor = DataProcessorFactory.get_processor(standard_data_type, raw_data)

        if processor:
            self.room_logger.debug(f"使用处理器: {processor.processor_name}")
            processed_data = processor.process(raw_data, standard_data_type)

            if 'data_type' not in processed_data:
                processed_data['data_type'] = standard_data_type
            logger.info(f"处理后的数据: {processed_data}")
            return processed_data
        else:
            self.room_logger.warning(f"未找到能处理该数据的处理器: data_type={data_type}, data={raw_data}")
            return {
                'timestamp': raw_data.get('timestamp', datetime.now().strftime('%Y-%m-%d %H:%M:%S')),
                'data_type': standard_data_type,
                'raw_data': raw_data,
                'value': raw_data.get('../data', 0)
            }

    def write_to_influxdb_handler(self, data: Dict[str, Any]):
        """将数据写入 InfluxDB"""
        if not self.write_to_influxdb:
            return
            
        try:
            # 初始化 InfluxDB客户端（懒加载）
            if self.influx_client is None:
                self.room_logger.info("正在初始化 InfluxDB客户端...")
                self.influx_client = InfluxdbClient()
                time.sleep(0.2)
                self.room_logger.info("InfluxDB客户端初始化成功")
            if self.redis_client is None:
                self.redis_client = RedisClient()
                self.room_logger.info("正在初始化 Redis客户端...")
                time.sleep(0.2)
                self.room_logger.info("Redis客户端初始化成功")

            data_type = data.get('data_type', 'unknown')
            device_id = data.get('device_id', 'unknown')
            fields = {
                data_type : data[data_type]
            }
                
            # 提取标签（tags）
            tags = {
                'roomId': self.room_id,
                'deviceId': device_id,
                'dataType': data_type
            }

            # 获取时间戳
            timestamp_str = data.get('timestamp')
            timestamp = None
            if timestamp_str:
                try:
                    # 尝试解析时间字符串
                    if isinstance(timestamp_str, str):
                        timestamp = datetime.strptime(timestamp_str, '%Y-%m-%d %H:%M:%S')
                    elif isinstance(timestamp_str, datetime):
                        timestamp = timestamp_str
                except (ValueError, TypeError) as e:
                    self.room_logger.warning(f"时间戳解析失败：{timestamp_str}, 错误：{e}")
                    timestamp = None
                
            # 如果时间戳无效或不存在，使用当前时间
            if timestamp is None:
                timestamp = datetime

            data_json = json.dumps({
                "deviceId": device_id,
                "value": data[data_type],
                "timestamp": timestamp.strftime('%Y-%m-%d %H:%M:%S')
            })

            # 记录最新设备数据到 Redis
            self.redis_client.record_room_sensor_data(self.room_id, data_type, device_id, data_json)
            logger.info(f"记录设备数据到 Redis - deviceId: {device_id}, roomId: {self.room_id}, dataType: {data_type}")
                
            # 写入 InfluxDB
            measurement = f"sensor_{data_type}"
            self.room_logger.info(f"写入 InfluxDB - measurement: {measurement}, tags: {tags}, fields: {fields}")
            success = self.influx_client.write_point(
                measurement=measurement,
                tags=tags,
                fields=fields,
                timestamp=timestamp
            )
                
            if success:
                self.room_logger.info(f"成功写入 InfluxDB: {measurement}, roomId: {self.room_id}, dataType: {data_type}")
            else:
                self.room_logger.warning(f"写入 InfluxDB 失败：{measurement}")
                    
        except (json.JSONDecodeError, ValueError, AttributeError, TypeError) as e:
            self.room_logger.error(f"写入 InfluxDB 异常：{type(e).__name__} - {str(e)}")
            import traceback
            self.room_logger.debug(traceback.format_exc())

    def on_message(self, client, userdata, msg):
        """MQTT 消息接收回调"""
        try:
            # 解析主题，格式如：data/101/temp
            topic_parts = msg.topic.split('/')
            if len(topic_parts) < 3:
                self.room_logger.warning(f"主题格式不正确: {msg.topic}")
                return

            topic_prefix = topic_parts[0]  # data
            room_id = topic_parts[1]  # 101
            data_type = topic_parts[2]  # temp, humi

            # 只处理本房间的消息
            if room_id != self.room_id:
                return

            self.room_logger.info(f"收到消息 - 主题：{msg.topic}，房间：{room_id}，类型：{data_type}")

            # 解析JSON数据
            try:
                payload = msg.payload.decode('utf-8')
                raw_data = json.loads(payload)
            except UnicodeDecodeError:
                payload = msg.payload.decode('gbk')
                raw_data = json.loads(payload)
            except Exception as e:
                self.room_logger.error(f"解析消息失败：{e}")
                return

            # 使用工厂模式处理数据
            processed_data = self.process_data(data_type, raw_data)

            if processed_data:
                self.write_to_influxdb_handler(processed_data)

        except json.JSONDecodeError as e:
            self.room_logger.error(f"JSON解析失败：{str(e)}，原始数据：{msg.payload}")
        except Exception as e:
            self.room_logger.error(f"处理传感器消息失败：{str(e)}")

    def watchdog_loop(self):
        """看门狗循环"""
        self.room_logger.info(f"【房间{self.room_id}】看门狗线程已启动")
        check_count = 0

        while self.running:
            time.sleep(10)
            check_count += 1
            try:
                self.check_data_timeout()

                if check_count % 3 == 0:
                    if self.last_data_time is not None:
                        time_diff = (datetime.now() - self.last_data_time).total_seconds()
                        self.room_logger.info(
                            f"【房间{self.room_id}】看门狗状态 - 最后数据：{self.last_data_time.strftime('%H:%M:%S')}，"
                            f"已过 {time_diff:.0f}秒，警告：{self.warning_sent}")
                    else:
                        elapsed = (datetime.now() - self.daemon_start_time).total_seconds()
                        self.room_logger.info(
                            f"【房间{self.room_id}】看门狗状态 - 从未收到数据，已运行 {elapsed:.0f}秒，警告：{self.warning_sent}")

                # 每 5 分钟输出一次各类型数据的统计信息
                if check_count % 30 == 0:
                    if hasattr(self, 'type_message_counts') and self.type_message_counts:
                        stats = ", ".join([f"{k}: {v}" for k, v in self.type_message_counts.items()])
                        self.room_logger.info(f"【房间{self.room_id}】各类型数据统计：{stats}")

            except Exception as e:
                self.room_logger.error(f"【房间{self.room_id}】看门狗检查异常：{str(e)}")

    def start(self):
        """启动守护进程"""
        if self.running:
            self.room_logger.warning(f"【房间{self.room_id}】守护进程已在运行中")
            return

        self.running = True
        self.daemon_start_time = datetime.now()

        # 创建MQTT客户端
        self.mqtt_client = MQTTService(
            broker_host=get_config('application', 'mqtt', 'broker_host'),
            broker_port=get_config('application', 'mqtt', 'broker_port'),
            username=get_config('application', 'mqtt', 'username'),
            password=get_config('application', 'mqtt', 'password'),
            client_id=f"mcp-sensor-daemon-{self.room_id}"
        )
        self.mqtt_client.client.on_message = self.on_message

        # 连接MQTT
        if self.mqtt_client.connect():
            time.sleep(0.5)
            if self.mqtt_client.is_connected:
                # 订阅主题
                result = self.mqtt_client.subscribe(self.topic)
                if result.get("success"):
                    self.subscribed_topics.append(self.topic)
                    self.room_logger.info(f"成功订阅主题：{self.topic}")
                else:
                    self.room_logger.error(f"订阅主题失败：{result.get('message')}")

                self.room_logger.info(f"【房间{self.room_id}】传感器数据记录守护进程已启动")
                self.room_logger.info(f"看门狗已启动：{self.data_timeout}秒无数据将报警")

                # 启动看门狗线程
                watchdog_thread = threading.Thread(target=self.watchdog_loop, daemon=True)
                watchdog_thread.start()

                try:
                    while self.running:
                        time.sleep(1)
                except KeyboardInterrupt:
                    self.stop()
            else:
                self.room_logger.error("MQTT 连接失败")
                self.running = False
        else:
            self.room_logger.error("传感器守护进程连接 MQTT 失败")
            self.running = False

    def stop(self):
        """停止守护进程"""
        self.room_logger.info(f"正在关闭【房间{self.room_id}】传感器守护进程...")
        self.running = False

        if self.mqtt_client and self.mqtt_client.is_connected:
            for topic in self.subscribed_topics:
                try:
                    self.mqtt_client.unsubscribe(topic)
                except:
                    pass

        if self.mqtt_client:
            self.mqtt_client.disconnect()

        if hasattr(self, 'type_message_counts') and self.type_message_counts:
            stats = ", ".join([f"{k}: {v}" for k, v in self.type_message_counts.items()])
            self.room_logger.info(f"【房间{self.room_id}】最终数据统计：{stats}")
                
        # 关闭 InfluxDB 连接
        if self.influx_client:
            self.influx_client.close()
            self.room_logger.info("InfluxDB 连接已关闭")

        self._close_database_connections()
    
    def _close_database_connections(self):
        """关闭数据库连接（防止重启时连接状态混乱）"""
        try:
            # 关闭 Redis 连接
            if hasattr(self, 'redis_client') and self.redis_client:
                try:
                    if hasattr(self.redis_client, '_client') and self.redis_client._client:
                        self.redis_client._client.close()
                        self.room_logger.info("Redis 连接已关闭")
                except Exception as e:
                    self.room_logger.warning(f"关闭 Redis 连接时出错：{e}")
                # 重置客户端状态
                self.redis_client._client = None
            
            # 重置单例实例，允许下次重新启动时重新创建
            from main.storage.redis_client import RedisClient
            RedisClient._instance = None
            self.room_logger.info("Redis 连接已重置")
        except Exception as e:
            self.room_logger.error(f"关闭数据库连接失败：{str(e)}")
        
        # 关闭数据库连接（重要：防止重启时连接状态混乱）
        self._close_database_connections()

def start_sensor_data_daemons(room_configs: list, custom_processors: List[DataProcessor] = None):
    """
    启动多个传感器数据记录守护进程

    Args:
        room_configs: 房间配置列表
        custom_processors: 自定义处理器列表（可选）
    """
    global sensor_daemons

    # 初始化处理器工厂
    DataProcessorFactory.initialize_default_processors()

    if custom_processors:
        for processor in custom_processors:
            DataProcessorFactory.register_processor(processor)

    for config in room_configs:
        room_id = config['room_id']

        daemon = SensorDataDaemon(
            room_id=room_id,
            dir_path=config['dir_path'],
            topic=config['topic'],
            max_lines=config['max_lines'],
            data_timeout=config['data_timeout']
        )

        daemon_thread = threading.Thread(target=daemon.start, daemon=True)
        daemon_thread.start()

        sensor_daemons[room_id] = daemon
        logger.info(f"已启动房间 {room_id} 的传感器记录守护进程")

def stop_sensor_data_daemons():
    """停止所有传感器数据记录守护进程"""
    global sensor_daemons
    for room_id, daemon in sensor_daemons.items():
        logger.info(f"正在停止房间 {room_id} 的传感器记录守护进程")
        daemon.stop()
    sensor_daemons.clear()
    # 重置数据库连接单例
    from main.storage.redis_client import RedisClient
    RedisClient._instance = None
    logger.info("已重置数据库连接单例")
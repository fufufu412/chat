import json
import time
import threading
import logging
import os
from typing import Dict, Any, Optional
from http.server import HTTPServer, BaseHTTPRequestHandler
import paho.mqtt.client as mqtt
from main.config import get_config
from main.storage.redis_client import RedisClient
from main.storage.mysql_client import MysqlClient
from main.utils.init_logger import setup_logging

setup_logging()
logger = logging.getLogger(__name__)


class MQTTDeviceStatusDaemon:
    def __init__(self, http_port: int = 8080):
        # 初始化客户端
        self.client_id = f"status-daemon-{int(time.time())}"
        self.client = mqtt.Client(client_id=self.client_id, protocol=mqtt.MQTTv5)
        self.mqtt_config = get_config("application", "mqtt")
        self.business_config = get_config("business")

        # MQTT 配置
        self.broker_host = self.mqtt_config["broker_host"]
        self.broker_port = self.mqtt_config["broker_port"]
        self.username = self.mqtt_config["username"]
        self.password = self.mqtt_config["password"]
        self.keepalive = self.mqtt_config["keepalive"]
        self.status_topic = self.mqtt_config["status_topic"]
        self.qos = self.mqtt_config["qos"]

        # 存储客户端
        self.redis_client = RedisClient()
        self.mysql_client = MysqlClient()

        # 状态标识
        self.is_running = False
        self.check_thread: Optional[threading.Thread] = None
        
        # HTTP 服务器
        self.http_port = http_port
        self.http_server: Optional[HTTPServer] = None
        self.http_thread: Optional[threading.Thread] = None

        # 设置回调
        self.client.on_connect = self._on_connect
        self.client.on_disconnect = self._on_disconnect
        self.client.on_message = self._on_message

        # 设置认证
        if self.username and self.password:
            self.client.username_pw_set(self.username, self.password)

    def _on_connect(self, client, userdata, flags, rc, properties=None):
        """MQTT连接回调"""
        if rc == 0:
            logger.info(f"成功连接MQTT服务器：{self.broker_host}:{self.broker_port}")
            # 订阅设备状态主题
            client.subscribe(self.status_topic, qos=self.qos)
            self.is_running = True
            # 启动闲置设备检查线程
            self._start_check_thread()
        else:
            err_reasons = {
                1: "协议版本错误", 2: "客户端ID被拒绝", 3: "服务器不可用",
                4: "用户名/密码错误", 5: "未授权"
            }
            logger.error(f"MQTT连接失败，返回码：{rc}，原因：{err_reasons.get(rc, '未知错误')}")
            self.is_running = False

    def _on_disconnect(self, client, userdata, rc, properties=None):
        """MQTT断开连接回调"""
        self.is_running = False
        if rc != 0:
            logger.warning(f"异常断开MQTT连接，错误码：{rc}，尝试重连...")
            self._reconnect()

    def _on_message(self, client, userdata, msg):
        """处理MQTT消息（核心）"""
        try:
            payload = json.loads(msg.payload.decode("utf-8"))
            logger.info(f"收到消息：{msg.topic} → {payload}")
            # 解析消息
            client_id = payload.get("client_id") or msg.topic.split("/")[1]
            status = payload.get("status")

            if status == self.mqtt_config['logout_device']:
                self.redis_client.delete_device_status(client_id)
                self.mysql_client.update_device_status(
                    client_id=client_id,
                    status="offline",
                    offline_reason=self.mqtt_config['logout_device']
                )
                return

            if not client_id or not status:
                logger.warning(f"无效消息：{msg.topic} → {payload}")
                return

            # 构造状态字典
            status_dict: Dict[str, Any] = {
                "status": status,
                'node_type': payload.get("nodeType", "unknown"),
                "last_active": payload.get("timestamp") or time.strftime("%Y-%m-%d %H:%M:%S"),
                "offline_reason": payload.get("type", None),
                "update_time": time.strftime("%Y-%m-%d %H:%M:%S")
            }
            
            # 如果是 controller 类型节点，添加电源状态
            if status_dict['node_type'] == 'controller':
                status_dict['power_state'] = payload.get("powerState", "unknown")

            # 同步到Redis（缓存）
            self.redis_client.set_device_status(client_id, status_dict)
            # 同步到MySQL（持久化）
            self.mysql_client.update_device_status(
                client_id=client_id,
                status=status,
                offline_reason=status_dict["offline_reason"]
            )
            logger.info(f"更新设备状态成功：{client_id} → {status}")

        except json.JSONDecodeError:

            logger.error(f"消息格式错误：{msg.payload}")
        except Exception as e:
            logger.error(f"处理消息失败：{str(e)}", exc_info=True)

    def _check_idle_devices(self):
        """检查闲置设备（兜底逻辑）"""
        logger.info(f"启动闲置设备检查任务，间隔：{self.business_config['check_interval']}秒")
        while self.is_running:
            try:
                # 从MySQL查询闲置超时的设备
                idle_devices = self.mysql_client.get_idle_devices(self.business_config["idle_timeout"])
                for client_id in idle_devices:
                    # 更新为离线（闲置超时）
                    self.redis_client.set_device_status(
                        client_id,
                        {
                            "status": "offline",
                            "last_active": None,
                            "offline_reason": "idle_timeout",
                            "update_time": time.strftime("%Y-%m-%d %H:%M:%S")
                        }
                    )
                    self.mysql_client.update_device_status(
                        client_id=client_id,
                        status="offline",
                        offline_reason="idle_timeout"
                    )
                    logger.warning(f"设备闲置超时，标记为离线：{client_id}")
                time.sleep(self.business_config["check_interval"])
            except Exception as e:
                logger.error(f"检查闲置设备失败：{str(e)}")
                time.sleep(self.business_config["check_interval"])

    def _start_check_thread(self):
        """启动闲置检查线程"""
        if not self.check_thread or not self.check_thread.is_alive():
            self.check_thread = threading.Thread(target=self._check_idle_devices, daemon=True)
            self.check_thread.start()
            logger.info("闲置设备检查线程已启动")

    def _reconnect(self):
        """MQTT重连逻辑"""
        while not self.is_running:
            try:
                logger.info("尝试重新连接MQTT服务器...")
                self.client.reconnect()
                time.sleep(5)
            except Exception as e:
                logger.error(f"MQTT重连失败：{str(e)}")
                time.sleep(10)

    def start(self):
        """启动守护进程"""
        try:
            logger.info("启动 MQTT 设备状态守护进程...")
            self.client.connect(self.broker_host, self.broker_port, self.keepalive)
            self.client.loop_start()  # 后台循环监听消息
            time.sleep(1)  # 等待连接完成
            if not self.is_running:
                logger.error("守护进程启动失败")
                return False
                
            # 启动 HTTP 服务器
            self._start_http_server()
                
            logger.info("MQTT 设备状态守护进程启动成功")
            return True
        except Exception as e:
            logger.error(f"启动守护进程失败：{str(e)}", exc_info=True)
            return False

    def stop(self):
        """停止守护进程"""
        logger.info("停止 MQTT 设备状态守护进程...")
        self.is_running = False
        # 停止 MQTT 循环
        self.client.loop_stop()
        self.client.disconnect()
        # 等待检查线程结束
        if self.check_thread and self.check_thread.is_alive():
            self.check_thread.join(timeout=5)
        # 停止 HTTP 服务器
        self._stop_http_server()
        # 关闭数据库连接（重要：防止连接状态混乱）
        self._close_database_connections()
        logger.info("MQTT 设备状态守护进程已停止")

    def _start_http_server(self):
        """启动 HTTP 服务器"""
        try:
            daemon_self = self

            class StatusHandler(BaseHTTPRequestHandler):
                # 添加 CORS 响应头
                def send_cors_headers(self):
                    """发送 CORS 响应头，允许跨域访问"""
                    self.send_header('Access-Control-Allow-Origin', '*')
                    self.send_header('Access-Control-Allow-Methods', 'GET, DELETE, OPTIONS')
                    self.send_header('Access-Control-Allow-Headers', 'Content-Type')
                    self.send_header('Access-Control-Max-Age', '86400')
                
                def do_OPTIONS(self):
                    """处理 CORS 预检请求"""
                    try:
                        self.send_response(200)
                        self.send_cors_headers()
                        self.send_header('Connection', 'close')
                        self.end_headers()
                    except Exception as e:
                        logger.error(f"处理 OPTIONS 请求失败：{str(e)}")
                
                def do_GET(self):
                    if self.path == '/online-nodes':
                        try:
                            # 从 Redis 查询所有在线设备
                            online_devices = daemon_self.redis_client.get_all_online_devices()

                            response_data = {
                                "success": True,
                                "total": len(online_devices),
                                "devices": online_devices,
                                "timestamp": time.strftime("%Y-%m-%d %H:%M:%S")
                            }

                            response_json = json.dumps(response_data, ensure_ascii=False)
                            response_body = response_json.encode('utf-8')

                            try:
                                # 先发送响应头
                                self.send_response(200)
                                self.send_header('Content-Type', 'application/json; charset=utf-8')
                                self.send_header('Content-Length', str(len(response_body)))
                                self.send_header('Connection', 'close')  # 强制关闭连接
                                self.send_cors_headers()  # 添加 CORS 头
                                self.end_headers()

                                # 发送响应体
                                self.wfile.write(response_body)
                                self.wfile.flush()
                            except (ConnectionAbortedError, ConnectionResetError, BrokenPipeError) as e:
                                # 客户端提前断开连接，这是正常的，不需要记录错误
                                logger.debug(f"客户端连接已断开：{e}")
                            except Exception as e:
                                logger.error(f"发送响应时出错：{str(e)}")

                        except Exception as e:
                            logger.error(f"查询在线节点失败：{str(e)}")
                            try:
                                error_data = {"success": False, "error": str(e)}
                                error_json = json.dumps(error_data)
                                error_body = error_json.encode('utf-8')

                                self.send_response(500)
                                self.send_header('Content-Type', 'application/json')
                                self.send_header('Content-Length', str(len(error_body)))
                                self.send_header('Connection', 'close')
                                self.send_cors_headers()  # 添加 CORS 头
                                self.end_headers()
                                self.wfile.write(error_body)
                                self.wfile.flush()
                            except:
                                pass  # 忽略发送错误响应时的异常
                    elif self.path == '/' or self.path == '/index.html':
                        # 返回 Web UI 页面
                        try:
                            ui_file_path = os.path.join(
                                os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
                                'web_ui',
                                'node_manager.html'
                            )
                            
                            with open(ui_file_path, 'r', encoding='utf-8') as f:
                                html_content = f.read()
                            
                            response_body = html_content.encode('utf-8')
                            
                            self.send_response(200)
                            self.send_header('Content-Type', 'text/html; charset=utf-8')
                            self.send_header('Content-Length', str(len(response_body)))
                            self.send_header('Connection', 'close')
                            self.send_cors_headers()  # 添加 CORS 头
                            self.end_headers()
                            
                            self.wfile.write(response_body)
                            self.wfile.flush()
                        except FileNotFoundError:
                            error_data = {"success": False, "error": "UI 文件未找到"}
                            error_json = json.dumps(error_data)
                            error_body = error_json.encode('utf-8')
                            
                            self.send_response(404)
                            self.send_header('Content-Type', 'application/json')
                            self.send_header('Content-Length', str(len(error_body)))
                            self.send_header('Connection', 'close')
                            self.send_cors_headers()  # 添加 CORS 头
                            self.end_headers()
                            self.wfile.write(error_body)
                        except Exception as e:
                            logger.error(f"返回 UI 页面失败：{str(e)}")
                            try:
                                error_data = {"success": False, "error": str(e)}
                                error_json = json.dumps(error_data)
                                error_body = error_json.encode('utf-8')
                                
                                self.send_response(500)
                                self.send_header('Content-Type', 'application/json')
                                self.send_header('Content-Length', str(len(error_body)))
                                self.send_header('Connection', 'close')
                                self.send_cors_headers()  # 添加 CORS 头
                                self.end_headers()
                                self.wfile.write(error_body)
                            except:
                                pass
                    else:
                        try:
                            self.send_response(404)
                            self.send_header('Connection', 'close')
                            self.end_headers()
                        except:
                            pass
                
                def do_DELETE(self):
                    """处理 DELETE 请求，用于注销节点"""
                    if self.path.startswith('/online-nodes/'):
                        try:
                            # 从 URL 中提取 client_id
                            # /online-nodes/{client_id} -> ['', 'online-nodes', '{client_id}']
                            parts = self.path.split('/')
                            if len(parts) >= 3 and parts[2]:
                                client_id = parts[2]  # 获取第三个部分（索引为 2）
                                
                                if not client_id:
                                    error_data = {"success": False, "error": "缺少 client_id"}
                                    self.send_response(400)
                                    self.send_header('Content-Type', 'application/json')
                                    self.send_header('Content-Length', str(len(json.dumps(error_data))))
                                    self.send_header('Connection', 'close')
                                    self.send_cors_headers()  # 添加 CORS 头
                                    self.end_headers()
                                    self.wfile.write(json.dumps(error_data).encode('utf-8'))
                                    return
                                
                                # 从 Redis 删除设备状态
                                deleted = daemon_self.redis_client.delete_device_status(client_id)

                                # 覆盖遗嘱消息
                                topic = f"device/{client_id}/status"
                                daemon_self .client.publish(topic,
                                                            payload=json.dumps({
                                                                "clients": client_id,
                                                                "status": daemon_self.mqtt_config['logout_device'],
                                                            })
                                                            , qos=1, retain=True)
                                
                                if deleted:
                                    response_data = {
                                        "success": True,
                                        "message": f"设备 {client_id} 已成功注销",
                                        "client_id": client_id,
                                        "timestamp": time.strftime("%Y-%m-%d %H:%M:%S")
                                    }
                                    logger.info(f"成功注销设备：{client_id}")
                                else:
                                    response_data = {
                                        "success": False,
                                        "message": f"设备 {client_id} 不存在或未找到",
                                        "client_id": client_id
                                    }
                                    logger.warning(f"注销设备失败：{client_id} 不存在")
                                
                                response_json = json.dumps(response_data, ensure_ascii=False)
                                response_body = response_json.encode('utf-8')
                                
                                status_code = 200 if deleted else 404
                                self.send_response(status_code)
                                self.send_header('Content-Type', 'application/json; charset=utf-8')
                                self.send_header('Content-Length', str(len(response_body)))
                                self.send_header('Connection', 'close')
                                self.send_cors_headers()  # 添加 CORS 头
                                self.end_headers()
                                self.wfile.write(response_body)
                                self.wfile.flush()
                            else:
                                error_data = {"success": False, "error": "无效的请求路径"}
                                self.send_response(400)
                                self.send_header('Content-Type', 'application/json')
                                self.send_header('Content-Length', str(len(json.dumps(error_data))))
                                self.send_header('Connection', 'close')
                                self.send_cors_headers()  # 添加 CORS 头
                                self.end_headers()
                                self.wfile.write(json.dumps(error_data).encode('utf-8'))
                    
                        except Exception as e:
                            logger.error(f"注销节点失败：{str(e)}")
                            try:
                                error_data = {"success": False, "error": str(e)}
                                error_json = json.dumps(error_data)
                                error_body = error_json.encode('utf-8')
                                
                                self.send_response(500)
                                self.send_header('Content-Type', 'application/json')
                                self.send_header('Content-Length', str(len(error_body)))
                                self.send_header('Connection', 'close')
                                self.send_cors_headers()  # 添加 CORS 头
                                self.end_headers()
                                self.wfile.write(error_body)
                                self.wfile.flush()
                            except:
                                pass
                    else:
                        try:
                            self.send_response(404)
                            self.send_header('Connection', 'close')
                            self.end_headers()
                        except:
                            pass

                def log_message(self, format, *args):
                    # 抑制 HTTP 日志输出
                    pass
                
                def version_string(self):
                    # 自定义服务器版本信息
                    return 'MQTT-Status-Daemon/1.0'

                def handle_one_request(self):
                    """重写 handle_one_request 方法，捕获所有异常"""
                    try:
                        super().handle_one_request()
                    except ConnectionAbortedError:
                        # 忽略连接中止错误
                        pass
                    except Exception as e:
                        logger.error(f"处理请求时出错：{str(e)}")

            self.http_server = HTTPServer(('0.0.0.0', self.http_port), StatusHandler)
            self.http_thread = threading.Thread(target=self.http_server.serve_forever, daemon=True)
            self.http_thread.start()
            logger.info(f"HTTP 服务器已启动，监听端口：{self.http_port}")
            logger.info(f"Web UI 访问地址：http://localhost:{self.http_port}/")
            logger.info(f"在线节点查询端点：http://localhost:{self.http_port}/online-nodes")
        except Exception as e:
            logger.error(f"启动 HTTP 服务器失败：{str(e)}")
        
    def _stop_http_server(self):
        """停止 HTTP 服务器"""
        if self.http_server:
            try:
                self.http_server.shutdown()
                self.http_server.server_close()
                logger.info("HTTP 服务器已停止")
            except Exception as e:
                logger.error(f"停止 HTTP 服务器失败：{str(e)}")
    
    def _close_database_connections(self):
        """关闭数据库连接（防止重启时连接状态混乱）"""
        try:
            # 关闭 MySQL 连接
            if hasattr(self.mysql_client, '_conn') and self.mysql_client._conn:
                if self.mysql_client._conn.open:
                    self.mysql_client._conn.close()
                    logger.info("MySQL 连接已关闭")
                # 重置连接状态，允许下次重新初始化
                self.mysql_client._conn = None
            
            # 关闭 Redis 连接
            if hasattr(self.redis_client, '_client') and self.redis_client._client:
                try:
                    self.redis_client._client.close()
                    logger.info("Redis 连接已关闭")
                except Exception as e:
                    logger.warning(f"关闭 Redis 连接时出错：{e}")
                # 重置客户端状态
                self.redis_client._client = None
            
            # 重置单例实例，允许下次重新启动时重新创建
            from main.storage.mysql_client import MysqlClient
            from main.storage.redis_client import RedisClient
            MysqlClient._instance = None
            RedisClient._instance = None
            logger.info("数据库连接已重置")
        except Exception as e:
            logger.error(f"关闭数据库连接失败：{str(e)}")
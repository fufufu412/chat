import signal
import sys
from main.daemon.core.mqtt_status_daemon import MQTTDeviceStatusDaemon
from main.config import get_config

# 全局守护进程实例
daemon = None

def signal_handler(signum, frame):
    """信号处理（优雅退出）"""
    print(f"\n收到退出信号：{signum}")
    if daemon:
        daemon.stop()
    sys.exit(0)

def main():
    global daemon
    # 注册信号处理（SIGINT: Ctrl+C, SIGTERM: 系统停止命令）
    signal.signal(signal.SIGINT, signal_handler)
    signal.signal(signal.SIGTERM, signal_handler)

    # 从配置读取 HTTP 端口（可选，默认 8080）
    http_port = get_config("application", "mqtt_status_daemon", "http_port")
    
    # 初始化并启动守护进程
    daemon = MQTTDeviceStatusDaemon(http_port=http_port)
    if not daemon.start():
        sys.exit(1)

    # 保持进程运行
    try:
        while daemon.is_running:
            sys.stdin.readline()
    except Exception as e:
        print(f"进程运行异常：{str(e)}")
        daemon.stop()
        sys.exit(1)

if __name__ == "__main__":
    main()
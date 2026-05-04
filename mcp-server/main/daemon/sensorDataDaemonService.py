import io
import logging
import sys
import os
import json5
import time
import signal
import atexit

from main.utils.init_logger import setup_logging

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8', errors='backslashreplace')
sys.stderr = io.TextIOWrapper(sys.stderr.buffer, encoding='utf-8', errors='backslashreplace')
sys.path.append(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from main.daemon.core.sensor_data_daemon import start_sensor_data_daemons

setup_logging()

# 配置日志
logger = logging.getLogger(__name__)


class SensorDaemonService:
    """
    传感器守护进程服务
    独立运行，负责数据采集
    """

    def __init__(self):
        self.running = False
        self.room_configs = []
        self.config_file = os.path.join(os.path.dirname(__file__), './config/room_configs.json5')
        self.pid_file = os.path.join(os.path.dirname(__file__), 'daemon.pid')

    def start(self):
        """启动服务"""
        try:
            logger.info("=" * 50)
            logger.info("传感器守护进程服务启动中...")
            logger.info("=" * 50)

            # 检查是否已经在运行
            if self._is_running():
                logger.error("服务已经在运行中")
                return False

            # 保存PID
            self._save_pid()

            # 注册信号处理
            signal.signal(signal.SIGINT, self._signal_handler)
            signal.signal(signal.SIGTERM, self._signal_handler)

            # 注册退出处理
            atexit.register(self.stop)

            # 加载配置
            if not self._load_config():
                return False

            # 启动传感器数据采集
            logger.info(f"加载了 {len(self.room_configs)} 个房间配置")
            start_sensor_data_daemons(self.room_configs)

            self.running = True

            logger.info("=" * 50)
            logger.info("传感器守护进程服务启动成功")
            logger.info(f"PID: {os.getpid()}")
            logger.info("=" * 50)

            # 保持服务运行
            self._keep_alive()

            return True

        except Exception as e:
            logger.error(f"启动服务失败: {str(e)}")
            return False

    def stop(self):
        """停止服务"""
        logger.info("正在停止传感器守护进程服务...")
        self.running = False

        # 清理PID文件
        if os.path.exists(self.pid_file):
            os.remove(self.pid_file)

        logger.info("传感器守护进程服务已停止")

    def _load_config(self) -> bool:
        """加载配置文件"""
        try:
            if not os.path.exists(self.config_file):
                logger.error(f"配置文件不存在: {self.config_file}")
                return False

            with open(self.config_file, 'r', encoding='utf-8') as f:
                self.room_configs = json5.load(f)

            if not isinstance(self.room_configs, list):
                logger.error("配置文件格式错误：应为房间配置列表")
                return False

            return True

        except Exception as e:
            logger.error(f"加载配置文件失败: {str(e)}")
            return False

    def _save_pid(self):
        """保存PID到文件"""
        try:
            with open(self.pid_file, 'w') as f:
                f.write(str(os.getpid()))
            logger.info(f"PID已保存到: {self.pid_file}")
        except Exception as e:
            logger.error(f"保存PID失败: {str(e)}")

    def _is_running(self) -> bool:
        """检查服务是否已经在运行"""
        if os.path.exists(self.pid_file):
            try:
                with open(self.pid_file, 'r') as f:
                    pid = int(f.read().strip())

                # 检查进程是否存在
                os.kill(pid, 0)
                return True
            except (ProcessLookupError, ValueError, OSError):
                # 进程不存在，删除旧的PID文件
                os.remove(self.pid_file)
            except Exception:
                pass
        return False

    def _signal_handler(self, signum, frame):
        """信号处理函数"""
        logger.info(f"接收到信号: {signum}")
        self.stop()
        sys.exit(0)

    def _keep_alive(self):
        """保持服务运行"""
        try:
            while self.running:
                time.sleep(1)
        except KeyboardInterrupt:
            logger.info("接收到键盘中断")
            self.stop()


def main():
    service = SensorDaemonService()
    service.start()

if __name__ == "__main__":
    main()
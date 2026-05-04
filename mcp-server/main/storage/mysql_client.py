import logging
from datetime import datetime
from sqlite3 import OperationalError

import pymysql
from typing import Dict, Any, Optional
from main.config import get_config
from main.utils.init_logger import setup_logging

setup_logging()
logger = logging.getLogger(__name__)
db_name = None

class MysqlClient:
    """MySQL客户端（连接池模式）"""
    _instance = None
    _conn = None

    def __new__(cls):
        if cls._instance is None:
            cls._instance = super().__new__(cls)
            # 从 YAML 配置读取参数
            mysql_config = get_config("application", "mysql")
            # 初始化 MySQL 连接
            cls._init_connection(mysql_config)
        return cls._instance

    @classmethod
    def _init_connection(cls, mysql_config: Dict[str, Any]):
        """初始化/重建 MySQL 连接"""
        global db_name
        try:
            db_name = mysql_config.get("database", "xiaozhi")
            logger.info(f"尝试连接 MySQL: {mysql_config['host']}:{mysql_config['port']}/{db_name}")
            
            # 先不指定数据库连接
            cls._conn = pymysql.connect(
                host=mysql_config["host"],
                port=mysql_config["port"],
                user=mysql_config["user"],
                password=mysql_config["password"],
                charset=mysql_config.get("charset", "utf8mb4"),
                cursorclass=pymysql.cursors.DictCursor
            )
            
            # 连接成功后选择数据库
            try:
                with cls._conn.cursor() as cursor:
                    cursor.execute(f"USE `{db_name}`")
                logger.info(f"成功选择数据库：{db_name}")
            except pymysql.err.OperationalError as e:
                if e.args[0] == 1049:
                    # 数据库不存在，尝试创建
                    logger.info(f"数据库 {db_name} 不存在，正在创建...")
                    with cls._conn.cursor() as cursor:
                        cursor.execute(f"CREATE DATABASE `{db_name}` DEFAULT CHARACTER SET utf8mb4")
                    cursor.execute(f"USE `{db_name}`")
                    logger.info(f"数据库 {db_name} 创建成功")
            
            # 初始化表结构
            cls._init_table()
            logger.info("MySQL 连接成功")
        except pymysql.err.OperationalError as e:
            if e.args[0] == 1049:
                logger.error(f"错误：数据库 '{db_name}' 不存在")
                logger.error("请检查配置文件中的数据库名是否正确")
            elif e.args[0] == 1045:
                logger.error(f"错误：MySQL 用户名或密码错误")
            else:
                logger.error(f"MySQL 错误：{str(e)}")
            raise RuntimeError(f"MySQL 连接失败：{str(e)}")
        except Exception as e:
            logger.error(f"MySQL 错误：{str(e)}")
            raise RuntimeError(f"MySQL 连接失败：{str(e)}")

    @classmethod
    def _init_table(cls):
        """初始化设备状态表"""
        create_sql = """
            CREATE TABLE IF NOT EXISTS device_status (
                id BIGINT AUTO_INCREMENT PRIMARY KEY,
                client_id VARCHAR(64) NOT NULL COMMENT '设备ID',
                status ENUM('online','offline','suspected_offline') NOT NULL COMMENT '状态',
                last_active DATETIME COMMENT '最后活跃时间',
                offline_reason VARCHAR(64) COMMENT '离线原因：abnormal_disconnect/normal_disconnect/idle_timeout',
                update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
                UNIQUE KEY uk_client_id (client_id)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='设备状态表';
            """
        try:
            with cls._conn.cursor() as cursor:
                cursor.execute(create_sql)
            cls._conn.commit()
        except Exception as e:
            cls._conn.rollback()
            logger.error(f"MySQL初始化表失败：{str(e)}")

    def _reconnect(self):
        """重连MySQL"""
        if self._conn and self._conn.open:
            self._conn.close()
        self._init_connection(self.mysql_config)

    def update_device_status(self, client_id: str, status: str, offline_reason: Optional[str] = None) -> bool:
        """
        更新设备状态到MySQL
        :param client_id: 设备ID
        :param status: 状态（online/offline/suspected_offline）
        :param offline_reason: 离线原因
        :return: 是否成功
        """
        last_active = datetime.now() if status == "online" else None
        sql = """
            INSERT INTO device_status (client_id, status, last_active, offline_reason)
            VALUES (%s, %s, %s, %s)
            ON DUPLICATE KEY UPDATE
            status = VALUES(status),
            last_active = VALUES(last_active),
            offline_reason = VALUES(offline_reason);
            """
        try:
            # 检查连接是否有效
            if not self._conn or not self._conn.open:
                self._reconnect()

            with self._conn.cursor() as cursor:
                cursor.execute(sql, (client_id, status, last_active, offline_reason))
            self._conn.commit()
            return True
        except OperationalError as e:
            logger.error(f"MySQL操作异常，尝试重连：{str(e)}")
            self._reconnect()
            return False
        except Exception as e:
            self._conn.rollback()
            logger.error(f"MySQL更新设备状态失败：{client_id} → {str(e)}")
            return False

    def get_idle_devices(self, idle_seconds: int = None) -> list:
        """获取闲置超时的在线设备"""
        # 优先使用传入参数，否则从配置读取
        idle_seconds = idle_seconds or get_config("business", "idle_timeout") or 45
        sql = """
        SELECT client_id FROM device_status
        WHERE status = 'online'
        AND TIMESTAMPDIFF(SECOND, update_time, NOW()) > %s;
        """
        try:
            if not self._conn or not self._conn.open:
                self._reconnect()

            with self._conn.cursor() as cursor:
                cursor.execute(sql, (idle_seconds,))
            return [row["client_id"] for row in cursor.fetchall()]
        except Exception as e:
            logger.error(f"MySQL查询闲置设备失败：{str(e)}")
            return []
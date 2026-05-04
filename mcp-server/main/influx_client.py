from typing import Dict, Any, Optional
from datetime import datetime
import threading
from influxdb_client import InfluxDBClient, Point, WritePrecision
from influxdb_client.client.write_api import SYNCHRONOUS
from config import get_config
from mcp.server.fastmcp.utilities.logging import get_logger

logger = get_logger(__name__)


class InfluxdbClient:
    """InfluxDB客户端（单例模式 + 线程安全）"""
    _instance = None
    _client = None
    _write_api = None
    _query_api = None
    _bucket = None
    _org = None
    _lock = threading.Lock()  # 线程锁

    def __new__(cls):
        if cls._instance is None:
            with cls._lock:  # 双重检查锁定
                if cls._instance is None:
                    cls._instance = super().__new__(cls)
                    # 从 YAML 配置读取参数
                    influxdb_config = get_config("application", "influxdb")
                    # 初始化 InfluxDB 连接
                    cls._init_connection(influxdb_config)
        return cls._instance

    @classmethod
    def _init_connection(cls, influxdb_config: Dict[str, Any]):
        """初始化 InfluxDB 连接"""
        try:
            cls._org = influxdb_config.get("org", "manager")
            cls._bucket = influxdb_config.get("bucket", "sensor_data")
            
            url = f"http://{influxdb_config['host']}:{influxdb_config['port']}"
            token = influxdb_config.get("token", "")
            
            logger.info(f"尝试连接 InfluxDB: {url}")
            
            # 创建 InfluxDB客户端
            cls._client = InfluxDBClient(
                url=url,
                token=token,
                org=cls._org
            )
            
            # 获取写入 API 和查询 API
            cls._write_api = cls._client.write_api(write_options=SYNCHRONOUS)
            cls._query_api = cls._client.query_api()
            
            # 验证连接（检查 bucket 是否存在）
            buckets_api = cls._client.buckets_api()
            bucket = buckets_api.find_bucket_by_name(cls._bucket)
            
            if bucket is None:
                logger.warning(f"Bucket '{cls._bucket}' 不存在，正在创建...")
                buckets_api.create_bucket(bucket_name=cls._bucket, org_id=cls._org)
                logger.info(f"Bucket '{cls._bucket}' 创建成功")
            else:
                logger.info(f"成功连接到 Bucket: {cls._bucket}")
            
            logger.info("InfluxDB 连接成功")
            
        except Exception as e:
            logger.error(f"InfluxDB 连接失败：{str(e)}")
            raise RuntimeError(f"InfluxDB 初始化失败：{str(e)}")

    @classmethod
    def write_point(cls, measurement: str, tags: Dict[str, str], 
                    fields: Dict[str, Any], timestamp: datetime = None) -> bool:
        """
        写入单个数据点到 InfluxDB
        :param measurement: 测量名称（表名）
        :param tags: 标签字典（用于索引和过滤）
        :param fields: 字段字典（实际数据值）
        :param timestamp: 时间戳，默认为当前 UTC 时间
        :return: 是否成功
        """
        try:
            # 确保已初始化（懒加载检查）
            if cls._write_api is None:
                logger.warning("InfluxDB 未初始化，尝试初始化...")
                cls()  # 触发初始化
            
            point = Point(measurement)
            
            # 添加标签
            for key, value in tags.items():
                point.tag(key, value)
            
            # 添加字段
            for key, value in fields.items():
                point.field(key, value)
            
            # 设置时间戳 - 始终使用 UTC 时间
            if timestamp is None:
                timestamp = datetime.utcnow()
            else:
                # 如果提供了本地时间，转换为 UTC
                from datetime import timezone
                if timestamp.tzinfo is None:
                    # 假设传入的是本地时间，转换为 UTC
                    import time as time_module
                    local_timestamp = timestamp.timestamp()
                    timestamp = datetime.fromtimestamp(local_timestamp, tz=timezone.utc)
                else:
                    # 已经是带时区的时间，转换为 UTC
                    timestamp = timestamp.astimezone(timezone.utc)
            
            point.time(timestamp, WritePrecision.NS)
            
            # 写入数据
            logger.info(f"写入数据：{measurement}," + 
                       ",".join([f"{k}={v}" for k, v in tags.items()]) + " " +
                       ",".join([f"{k}={v}" for k, v in fields.items()]) + f" {int(timestamp.timestamp() * 1e9)}")
            cls._write_api.write(bucket=cls._bucket, org=cls._org, record=point)
            return True
            
        except Exception as e:
            logger.error(f"InfluxDB 写入数据失败：{str(e)}")
            import traceback
            logger.debug(traceback.format_exc())
            return False

    @classmethod
    def write_points(cls, measurement: str, data_list: list) -> bool:
        """
        批量写入数据点到 InfluxDB
        :param measurement: 测量名称
        :param data_list: 数据列表，每个元素包含 tags, fields, timestamp
        :return: 是否成功
        """
        try:
            points = []
            for data in data_list:
                point = Point(measurement)
                
                # 添加标签
                for key, value in data.get("tags", {}).items():
                    point.tag(key, value)
                
                # 添加字段
                for key, value in data.get("fields", {}).items():
                    point.field(key, value)
                
                # 设置时间戳
                if "timestamp" in data:
                    point.time(data["timestamp"], WritePrecision.NS)
                
                points.append(point)
            
            # 批量写入
            logger.info(f"批量写入数据：{points}")
            cls._write_api.write(bucket=cls._bucket, org=cls._org, record=points)
            return True
            
        except Exception as e:
            logger.error(f"InfluxDB 批量写入数据失败：{str(e)}")
            return False

    @classmethod
    def query(cls, query_str: str, start_time: str = "-1h", end_time: str = "now") -> list:
        """
        查询 InfluxDB 数据
        :param query_str: Flux 查询语句（不包含 from 和 range）
        :param start_time: 开始时间，如 "-1h", "-24h", "2023-01-01T00:00:00Z"
        :param end_time: 结束时间，默认为 "now"
        :return: 查询结果列表
        """
        try:
            # 构建完整的 Flux 查询
            full_query = f'''from(bucket: "{cls._bucket}")
  |> range(start: {start_time})
  {query_str.strip()}'''

            result = cls._query_api.query(query=full_query, org=cls._org)
            
            # 解析结果
            data = []
            for table in result:
                for record in table.records:
                    data.append({
                        "measurement": record.get_measurement(),
                        "tags": record.values.get("_tags", {}),
                        "field": record.get_field(),
                        "value": record.get_value(),
                        "time": record.get_time()
                    })
            
            logger.info(f"查询到 {len(data)} 条记录")
            if data:
                logger.info(f"第一条记录：{data[0]}")
            return data
            
        except Exception as e:
            logger.error(f"InfluxDB 查询失败：{str(e)}")
            import traceback
            logger.error(traceback.format_exc())
            return []

    @classmethod
    def query_latest(cls, measurement: str, tags: Dict[str, str] = None, 
                     field: str = None, limit: int = 1) -> list:
        """
        查询最新的数据
        :param measurement: 测量名称
        :param tags: 标签过滤条件
        :param field: 字段名
        :param limit: 返回记录数
        :return: 查询结果列表
        """
        try:
            # 构建 Flux 查询
            query = f'|> filter(fn: (r) => r._measurement == "{measurement}")'
            
            if tags:
                for key, value in tags.items():
                    query += f'\n  |> filter(fn: (r) => r["{key}"] == "{value}")'
            
            if field:
                query += f'\n  |> filter(fn: (r) => r._field == "{field}")'
            
            query += f'\n  |> last()'
            
            return cls.query(query, start_time="-30d")
            
        except Exception as e:
            logger.error(f"InfluxDB 查询最新数据失败：{str(e)}")
            return []

    @classmethod
    def query_recent(
            cls,
            measurement: str,
            tags: Optional[Dict[str, str]] = None,
            field: Optional[str] = None,
            time_value: int = 3600,
            time_unit: str = "s",
            limit: int = 100
    ) -> list:
        """
        查询最近一段时间的数据（支持秒/分钟/小时）
        :param measurement: 测量名称
        :param tags: 标签过滤条件
        :param field: 字段名
        :param time_value: 时间数值（配合time_unit使用）
        :param time_unit: 时间单位，可选值：s(秒)、m(分钟)、h(小时)
        :param limit: 最大返回记录数
        :return: 查询结果列表
        """
        # 校验时间单位合法性
        valid_units = ["s", "m", "h"]
        if time_unit not in valid_units:
            logger.error(f"无效的时间单位：{time_unit}，仅支持{valid_units}")
            return []

        # 校验时间数值为正整数
        if not isinstance(time_value, int) or time_value <= 0:
            logger.error(f"时间数值必须为正整数：{time_value}")
            return []

        try:
            # 构建 Flux 查询（核心逻辑不变）
            query = f'|> filter(fn: (r) => r._measurement == "{measurement}")'

            if tags:
                for key, value in tags.items():
                    # 转义特殊字符，避免Flux语法错误
                    safe_value = value.replace('"', '\\"')
                    query += f'\n  |> filter(fn: (r) => r["{key}"] == "{safe_value}")'

            if field:
                query += f'\n  |> filter(fn: (r) => r._field == "{field}")'

            query += f'\n  |> sort(columns: ["_time"], desc: true)'
            query += f'\n  |> limit(n: {limit})'

            # 构建InfluxDB的起始时间（格式：-数值+单位，如 -60s、-5m、-1h）
            start_time = f"-{time_value}{time_unit}"
            return cls.query(query, start_time=start_time)

        except Exception as e:
            logger.error(f"InfluxDB 查询最近数据失败：{str(e)}")
            return []

    @classmethod
    def close(cls):
        """关闭 InfluxDB 连接"""
        try:
            if cls._client:
                cls._client.close()
                cls._client = None
                cls._write_api = None
                cls._query_api = None
                logger.info("InfluxDB 连接已关闭")
        except Exception as e:
            logger.error(f"关闭 InfluxDB 连接失败：{str(e)}")

    @classmethod
    def check_data_exists(cls, measurement: str) -> dict:
        """
        检查指定测量名称的数据是否存在
        :param measurement: 测量名称
        :return: 包含统计信息的字典
        """
        try:
            # 查询最近 1 小时的数据量
            query = f'''
from(bucket: "{cls._bucket}")
  |> range(start: -1h)
  |> filter(fn: (r) => r._measurement == "{measurement}")
  |> count()
            '''
            
            result = cls._query_api.query(query=query, org=cls._org)
            
            count = 0
            for table in result:
                for record in table.records:
                    count = record.get_value()
            
            return {
                "exists": count > 0,
                "count": count,
                "measurement": measurement,
                "bucket": cls._bucket
            }
            
        except Exception as e:
            logger.error(f"检查数据存在性失败：{str(e)}")
            return {"exists": False, "error": str(e)}
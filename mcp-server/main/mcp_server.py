import io
import sys
import os
from mcp.server.fastmcp import FastMCP
from mcp.server.fastmcp.utilities.logging import get_logger
from config import get_config
from influx_client import InfluxdbClient
from redis_client import RedisClient
from services.mqtt_service import MQTTService
from services.location_service import LocationService
from services.time_service import TimeService
from services.email_service import get_email_sender
from services.movie_search_service import MovieSearchService

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8', errors='backslashreplace')
sys.stderr = io.TextIOWrapper(sys.stderr.buffer, encoding='utf-8', errors='backslashreplace')
sys.path.append(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

requests = None
url = None
csv_directory = get_config('application', 'temp', 'csv_download')
default_email = get_config('user', 'QQ_Mail')
search_movies_api_url = get_config('application', 'search_movies', 'api_url')
search_movies_api_token = get_config('application', 'search_movies', 'api_token')

TOOL_DESCRIPTIONS = {
    'get_location_info': get_config('application', 'tools', 'get_location_info', 'description'),
    'get_current_time': get_config('application', 'tools', 'get_current_time', 'description'),
    'search_movies': get_config('application', 'tools', 'search_movies', 'description'),
    'send_email': get_config('application', 'tools', 'send_email', 'description'),
    'send_mqtt_message': get_config('application', 'tools', 'send_device_command_message', 'description'),
    'get_sensor_data_log': get_config('application', 'tools', 'get_sensor_data_transform_trends', 'description'),
    'get_online_nodes': get_config('application', 'tools', 'get_online_nodes', 'description'),
    'get_current_room_sensor_data': get_config('application', 'tools', 'get_current_room_sensor_data', 'description'),
}
TOOL_NAMES = {
    'get_location_info': get_config('application', 'tools', 'get_location_info', 'name'),
    'get_current_time': get_config('application', 'tools', 'get_current_time', 'name'),
    'search_movies': get_config('application', 'tools', 'search_movies', 'name'),
    'send_email': get_config('application', 'tools', 'send_email', 'name'),
    'send_mqtt_message': get_config('application', 'tools', 'send_device_command_message', 'name'),
    'get_sensor_data_log': get_config('application', 'tools', 'get_sensor_data_transform_trends', 'name'),
    'get_online_nodes': get_config('application', 'tools', 'get_online_nodes', 'name'),
    'get_current_room_sensor_data': get_config('application', 'tools', 'get_current_room_sensor_data', 'name'),
}

TAG = __name__
mcp = FastMCP(TAG, log_level="INFO", host="0.0.0.0", port=8000)
logger = get_logger(TAG)

# influx_client = InfluxdbClient()
# redis_client = RedisClient()
location_service = LocationService()
time_service = TimeService()
movie_search_service = MovieSearchService(csv_directory=csv_directory, api_url=search_movies_api_url,
    api_token=search_movies_api_token,default_email=default_email
)
# mqtt_service = MQTTService(
#     broker_host=get_config('application', 'mqtt', 'broker_host'),
#     broker_port=get_config('application', 'mqtt', 'broker_port'),
#     username=get_config('application', 'mqtt', 'username'),
#     password=get_config('application', 'mqtt', 'password'),
#     client_id=get_config('application', 'mqtt', 'client_id')
# )
email_sender = get_email_sender()
# mqtt_service.connect()


@mcp.tool(name=TOOL_NAMES['get_location_info'], description=TOOL_DESCRIPTIONS['get_location_info'])
def get_location_info() -> dict:
    return location_service.get_location()

@mcp.tool(name=TOOL_NAMES['get_current_time'], description=TOOL_DESCRIPTIONS['get_current_time'])
def get_current_time() -> dict:
    return time_service.get_current_time()

@mcp.tool(name=TOOL_NAMES['search_movies'], description=TOOL_DESCRIPTIONS['search_movies'])
def search_movies(search_key: str, selected_index: str = "0", send_email_after: bool = True, to_email: str = None,
                  email_content: str = None, cc_emails: str = None
) -> dict:
    try:
        # 调用电影搜索服务
        result = movie_search_service.search_movies(
            search_key=search_key,
            selected_index=selected_index
        )

        # 如果搜索成功但需要额外发送邮件（服务内部可能没有发送）
        if result.get("success") and send_email_after and to_email:
            # 检查是否已经发送了邮件
            if not result.get("email_sent"):
                renamed_csv_path = result.get("renamed_csv_path")
                if renamed_csv_path and os.path.exists(renamed_csv_path):
                    # 发送邮件
                    mail_subject = f"影视资源搜索结果：{search_key}"
                    mail_content = email_content or f"您好，这是您搜索的影视资源 '{search_key}' 的详细数据，请查看附件。"

                    # 解析抄送邮箱列表
                    cc_list = None
                    if cc_emails and cc_emails.strip():
                        cc_list = [email.strip() for email in cc_emails.split(',')]

                    email_result = email_sender.send_email(
                        to_email=to_email,
                        subject=mail_subject,
                        content=mail_content,
                        cc_emails=cc_list,
                        is_html=False,
                        attachments=[renamed_csv_path]
                    )

                    result["email_sent"] = email_result.get("success", False)
                    result["email_result"] = email_result.get("message", "")
                    result["to_email"] = to_email

        return result

    except Exception as e:
        logger.error(f"搜索电影时发生错误：{str(e)}")
        return {
            "success": False,
            "error": "-1",
            "message": f"搜索电影失败：{str(e)}"
        }

@mcp.tool(name=TOOL_NAMES['send_email'], description=TOOL_DESCRIPTIONS['send_email'])
def send_email(to_email: str, content: str, subject: str, cc_emails: str = None, is_html: bool = False, attachments: str = None
) -> dict:
    """发送电子邮件"""
    try:
        # 解析抄送邮箱列表
        cc_list = None
        if cc_emails and cc_emails.strip():
            cc_list = [email.strip() for email in cc_emails.split(',')]

        # 解析附件列表
        attachment_list = None
        if attachments and attachments.strip():
            attachment_list = [path.strip() for path in attachments.split(',')]

        return email_sender.send_email(
            to_email=to_email,
            subject=subject,
            content=content,
            cc_emails=cc_list,
            is_html=is_html,
            attachments=attachment_list
        )
    except Exception as e:
        logger.error(f"发送邮件时发生错误：{str(e)}")
        return {
            "success": False,
            "message": f"发送邮件失败：{str(e)}"
        }

# @mcp.tool(name=TOOL_NAMES['send_device_command_message'], description= TOOL_DESCRIPTIONS['send_device_command_message'])
# def send_device_command_message(topic: str, payload: str, qos: int = 1) -> dict:
#
#     # 参数验证
#     if not topic or not isinstance(topic, str):
#         return {
#             "success": False,
#             "message": "主题不能为空且必须是字符串",
#             "qos": qos,
#             "topic": topic
#         }
#
#     # 验证并转换 QoS
#     try:
#         qos = int(qos) if qos is not None else 1
#         if qos not in [0, 1, 2]:
#             return {
#                 "success": False,
#                 "message": f"QoS 必须为 0、1 或 2，当前值：{qos}",
#                 "qos": qos,
#                 "topic": topic
#             }
#     except (TypeError, ValueError):
#         return {
#             "success": False,
#             "message": f"QoS 必须是整数 0、1 或 2，当前值：{qos}",
#             "qos": qos,
#             "topic": topic
#         }
#
#     # 验证 payload
#     if payload is None:
#         payload = ""
#     elif not isinstance(payload, str):
#         try:
#             import json
#             payload = json.dumps(payload, ensure_ascii=False)
#         except (TypeError, ValueError):
#             # JSON 序列化失败时，转换为字符串
#             payload = str(payload)
#
#     try:
#         logger.info(f"准备发送 MQTT 消息 - 主题：{topic}，QoS：{qos}，内容长度：{len(payload)}")
#
#         result = mqtt_service.publish(topic, payload, qos)
#
#         # 记录发送结果
#         if result.get("success", False):
#             logger.info(f"MQTT 消息发送成功 - 主题：{topic}，QoS：{qos}")
#         else:
#             logger.warning(f"MQTT 消息发送失败 - 主题：{topic}，原因：{result.get('message', '未知错误')}")
#
#         return {
#             "success": result.get("success", False),
#             "message": result.get("message", f"消息已发送到主题 {topic}，QoS={qos}"),
#             "qos": qos,
#             "topic": topic
#         }
#     except Exception as e:
#         logger.error(f"发送 MQTT 消息时发生错误：{str(e)}")
#         return {
#             "success": False,
#             "message": f"发送失败：{str(e)}",
#             "qos": qos,
#             "topic": topic
#         }
#
# @mcp.tool(name=TOOL_NAMES['get_sensor_data_transform_trends'], description=TOOL_DESCRIPTIONS['get_sensor_data_transform_trends'])
# def get_sensor_data_transform_trends( lines: int, roomId: str,  time_value: int, time_unit: str, data_type: str) -> dict:
#     """从 InfluxDB 读取传感器数据日志"""
#     try:
#         # 映射数据类型到 measurement 名称
#         measurement_map = {
#             'temperature': 'sensor_temperature',
#             'humidity': 'sensor_humidity',
#             'pm25': 'sensor_pm25',
#             'co2': 'sensor_co2',
#             'tvoc': 'sensor_tvoc',
#             'light': 'sensor_light',
#             'noise': 'sensor_noise',
#             'pressure': 'sensor_pressure'
#         }
#
#         measurement = measurement_map.get(data_type.lower(), f'sensor_{data_type}')
#         logger.info(f"准备从 InfluxDB 中查询数据 - 房间：{roomId}, 类型：{data_type}, 查询的数据总数：{lines}")
#
#         results = influx_client.query_recent(
#             measurement=measurement,
#             tags={'roomId': roomId},
#             field=data_type,
#             time_value=time_value,
#             time_unit=time_unit,
#             limit=lines
#         )
#         logger.info(f"从 InfluxDB 中查询了 {len(results)} 条数据 - 房间：{roomId}, 类型：{data_type}")
#
#         total_lines = len(results)
#
#         if not results:
#             logger.warning(f"InfluxDB 中没有找到数据 - 房间：{roomId}, 类型：{data_type}")
#             return {
#                 "success": True,
#                 "message": "未找到数据",
#                 "total_lines": 0,
#                 "content": ""
#             }
#
#         # 格式化输出内容
#         log_lines = []
#         for i, record in enumerate(results, 1):
#             timestamp = record.get('time', 'N/A')
#             value = record.get('value', 'N/A')
#
#             # 格式化时间戳
#             if timestamp:
#                 try:
#                     if hasattr(timestamp, 'strftime'):
#                         time_str = timestamp.strftime('%Y-%m-%d %H:%M:%S')
#                     else:
#                         time_str = str(timestamp)
#                 except (ValueError, TypeError, AttributeError) as e:
#                     logger.warning(f"时间戳格式化失败：{timestamp}, 错误：{e}")
#                     time_str = str(timestamp)
#             else:
#                 time_str = 'N/A'
#
#             log_lines.append(f"[{time_str}] {data_type}: {value}")
#
#         log_content = '\n'.join(log_lines)
#
#         logger.info(f"从 InfluxDB 查询传感器数据 - 房间：{roomId}, 类型：{data_type}, 记录数：{total_lines}")
#
#         return {
#             "success": True,
#             "data_source": "InfluxDB",
#             "room_id": roomId,
#             "data_type": data_type,
#             "measurement": measurement,
#             "total_lines": total_lines,
#             "showing_lines": min(lines, total_lines),
#             "content": log_content
#         }
#
#     except Exception as e:
#         logger.error(f"从 InfluxDB 查询传感器数据失败：{str(e)}")
#         import traceback
#         logger.debug(traceback.format_exc())
#         return {
#             "success": False,
#             "message": f"查询失败：{str(e)}",
#             "error": str(e),
#             "data_source": "InfluxDB"
#         }
#
# @mcp.tool(name=TOOL_NAMES['get_online_nodes'], description=TOOL_DESCRIPTIONS['get_online_nodes'])
# def get_online_nodes() -> dict:
#     devices = redis_client.get_all_online_devices()
#     logger.info(f"所有在线设备：{devices}")
#     return {
#         "success": True,
#         "message": "获取成功",
#         "data": devices
#     }
#
# @mcp.tool(name=TOOL_NAMES['get_current_room_sensor_data'], description=TOOL_DESCRIPTIONS['get_current_room_sensor_data'])
# def get_current_room_sensor_data(roomId: str, data_type: str) -> dict:
#     data = redis_client.get_room_sensor_data(roomId, data_type)
#     logger.info(f"获取房间 {roomId} 的传感器数据 - 类型：{data_type}，结果：{data}")
#     return data


if __name__ == "__main__":
    logger.info("Starting MCP Server...")
    mcp.run(transport="streamable-http")
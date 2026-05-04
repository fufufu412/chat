"""简单测试 InfluxDB 读写"""
from datetime import datetime, timezone
import time

from main.storage.influx_client import InfluxdbClient

client = InfluxdbClient()

print("=" * 60)
print("测试 1: 使用 UTC 时间写入")
print("=" * 60)

# 使用 UTC 时间写入
utc_now = datetime.now(timezone.utc)
print(f"UTC 时间：{utc_now}")
print(f"时间戳：{utc_now.timestamp()}")

success = client.write_point(
    measurement="test_temp",
    tags={"room": "test_room"},
    fields={"value": 26.0},
    timestamp=utc_now
)
print(f"写入成功：{success}")

time.sleep(2)

# 查询
print("\n查询最近 1 小时数据:")
results = client.query(
    '|> filter(fn: (r) => r._measurement == "test_temp")',
    start_time="-1h"
)
print(f"查询到 {len(results)} 条记录")
for r in results:
    print(f"  - {r}")

print("\n" + "=" * 60)
print("测试 2: 不使用时间戳（让系统自动使用 UTC）")
print("=" * 60)

success2 = client.write_point(
    measurement="test_temp2",
    tags={"room": "test_room2"},
    fields={"value": 27.0}
)
print(f"写入成功：{success2}")

time.sleep(2)

# 查询
print("\n查询最近 1 小时数据:")
results2 = client.query(
    '|> filter(fn: (r) => r._measurement == "test_temp2")',
    start_time="-1h"
)
print(f"查询到 {len(results2)} 条记录")
for r in results2:
    print(f"  - {r}")

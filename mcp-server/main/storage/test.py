from main.storage.influx_client import InfluxdbClient

client = InfluxdbClient()

# 检查数据是否存在
check_result = client.check_data_exists("sensor_temperature")
print(f"检查结果：{check_result}")

# 查询数据 - 使用 query_recent 方法（扩大时间范围）
results = client.query_recent(
    measurement="sensor_temperature",
    tags={"roomId": "101"},
    field="temperature",  # 修改为实际的字段名
    hours=720,  # 30 天
    limit=10
)
print(f"查询到 {len(results)} 条记录")
for i, result in enumerate(results):
    print(f"记录 {i+1}:")
    print(f"  测量：{result.get('measurement')}")
    print(f"  标签：{result.get('tags')}")
    print(f"  字段：{result.get('field')} = {result.get('value')}")
    print(f"  时间：{result.get('time')}")
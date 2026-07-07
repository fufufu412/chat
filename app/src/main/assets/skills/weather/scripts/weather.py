#!/usr/bin/env python3
"""
天气查询脚本 — 调用 Open-Meteo API 获取当前天气 + 逐小时预报

依赖：Termux 自带 curl + Python3 标准库
API：https://open-meteo.com/（免费，无需 API Key）

P1 协议化重构:通过 emit() 双通道输出(摘要 + 产物落盘)
"""

import argparse
import json
import subprocess
import sys

# output 由 TermuxTool 通过 PYTHONPATH 注入
from output import emit, emit_error

TIMEOUT = 15

# ── WMO 天气代码 → 中文描述 ──────────────────────────────────
WMO_CODES = {
    0: "晴天",
    1: "大部晴朗",
    2: "多云",
    3: "阴天",
    45: "有雾",
    48: "霜雾",
    51: "毛毛雨(小)",
    53: "毛毛雨(中)",
    55: "毛毛雨(大)",
    56: "冻毛毛雨(小)",
    57: "冻毛毛雨(大)",
    61: "小雨",
    63: "中雨",
    65: "大雨",
    66: "冻雨(小)",
    67: "冻雨(大)",
    71: "小雪",
    73: "中雪",
    75: "大雪",
    77: "雪粒",
    80: "阵雨(小)",
    81: "阵雨(中)",
    82: "阵雨(大)",
    85: "阵雪(小)",
    86: "阵雪(大)",
    95: "雷暴",
    96: "雷暴+小冰雹",
    99: "雷暴+大冰雹",
}


def weather_text(code):
    return WMO_CODES.get(code, f"未知 ({code})")


def build_url(lat, lng):
    current_params = (
        "temperature_2m,relative_humidity_2m,apparent_temperature,"
        "weather_code,wind_speed_10m,wind_direction_10m,precipitation"
    )
    hourly_params = (
        "temperature_2m,relative_humidity_2m,wind_speed_10m,"
        "weather_code,precipitation_probability"
    )
    return (
        f"https://api.open-meteo.com/v1/forecast"
        f"?latitude={lat}&longitude={lng}"
        f"&current={current_params}"
        f"&hourly={hourly_params}"
        f"&timezone=auto"
    )


def curl_get(url):
    result = subprocess.run(
        [
            "curl", "-sS", "-m", str(TIMEOUT), "-L",
            "-H", "Accept: application/json",
            url,
        ],
        capture_output=True, text=True, timeout=TIMEOUT + 5,
    )
    if result.returncode != 0:
        raise RuntimeError(f"curl 失败 (exit={result.returncode}): {result.stderr.strip()}")
    return result.stdout


def fetch_weather(lat, lng, hours):
    url = build_url(lat, lng)
    raw = curl_get(url)
    try:
        data = json.loads(raw)
    except json.JSONDecodeError:
        raise RuntimeError(f"API 返回非 JSON 数据: {raw[:200]}")

    if "error" in data:
        raise RuntimeError(f"API 返回错误: {data['error']}")

    # 裁剪 hourly 数据到指定小时数
    hourly = data.get("hourly", {})
    if hourly:
        for key in list(hourly.keys()):
            if isinstance(hourly[key], list) and len(hourly[key]) > hours:
                hourly[key] = hourly[key][:hours]

    return data


def build_output(data):
    """将 API 数据加工为结构化 JSON 输出"""
    output = {}

    # ── 当前天气 ──
    current = data.get("current", {})
    if current:
        output["current"] = {
            "time": current.get("time"),
            "temperature": current.get("temperature_2m"),
            "temperature_unit": current.get("temperature_2m_unit", "°C"),
            "apparent_temperature": current.get("apparent_temperature"),
            "humidity": current.get("relative_humidity_2m"),
            "wind_speed": current.get("wind_speed_10m"),
            "wind_direction": current.get("wind_direction_10m"),
            "weather_code": current.get("weather_code"),
            "weather_description": weather_text(current.get("weather_code")),
            "precipitation": current.get("precipitation"),
        }

    # ── 逐小时预报 ──
    hourly = data.get("hourly", {})
    times = hourly.get("time", [])
    if times:
        hourly_list = []
        for i, t in enumerate(times):
            entry = {
                "time": t,
                "weather_code": _safe_get(hourly.get("weather_code"), i),
                "weather_description": weather_text(_safe_get(hourly.get("weather_code"), i)),
                "temperature": _safe_get(hourly.get("temperature_2m"), i),
                "humidity": _safe_get(hourly.get("relative_humidity_2m"), i),
                "wind_speed": _safe_get(hourly.get("wind_speed_10m"), i),
                "precipitation_probability": _safe_get(hourly.get("precipitation_probability"), i),
            }
            hourly_list.append(entry)
        output["hourly"] = hourly_list

    if not output:
        output = {"message": "未获取到天气数据"}

    return output


def _safe_get(lst, index):
    """安全获取列表元素"""
    if isinstance(lst, list) and index < len(lst):
        return lst[index]
    return None


def validate_coord(lat, lng):
    if lat < -90 or lat > 90:
        raise ValueError(f"纬度超出范围：{lat}（应为 -90 ~ 90）")
    if lng < -180 or lng > 180:
        raise ValueError(f"经度超出范围：{lng}（应为 -180 ~ 180）")


def build_human_summary(data: dict) -> str:
    """根据 API 数据生成 LLM 友好的中文摘要(1500 字符内)。"""
    lines = []
    current = data.get("current", {})
    if current:
        city_guess = ""  # 城市名由调用方通过 SKILL_LOCATION 注入
        temp = current.get("temperature")
        weather = current.get("weather_description") or "未知"
        humidity = current.get("humidity")
        wind_speed = current.get("wind_speed")
        lines.append(
            f"当前天气:{weather},温度 {temp}°C,"
            f"湿度 {humidity}%,风速 {wind_speed} km/h"
        )
    hourly = data.get("hourly", [])
    if hourly:
        lines.append(f"\n未来 {len(hourly)} 小时预报:")
        for h in hourly[:24]:  # 摘要只列前 24 条
            t = h.get("time", "?")
            desc = h.get("weather_description", "?")
            temp = h.get("temperature", "?")
            lines.append(f"  {t} {desc} {temp}°C")
        if len(hourly) > 24:
            lines.append(f"  (后续 {len(hourly) - 24} 条见产物 JSON)")
    if not lines:
        return "未获取到天气数据"
    return "\n".join(lines)


def main():
    parser = argparse.ArgumentParser(description="天气查询")
    parser.add_argument("lat", type=float, help="纬度")
    parser.add_argument("lng", type=float, help="经度")
    parser.add_argument(
        "--hours", "-n", type=int, default=24,
        help="显示未来多少小时的预报（默认 24，最大 168）",
    )
    args = parser.parse_args()

    try:
        validate_coord(args.lat, args.lng)
    except ValueError as e:
        emit_error(f"错误: {e}")
        sys.exit(1)

    hours = min(max(1, args.hours), 168)

    try:
        result = fetch_weather(args.lat, args.lng, hours)
    except Exception as e:
        emit_error(f"获取失败: {e}")
        sys.exit(1)

    output = build_output(result)
    summary = build_human_summary(output)
    # P1 协议化重构:双通道输出(摘要给 LLM,完整 payload 落盘)
    emit(summary, output)


if __name__ == "__main__":
    main()

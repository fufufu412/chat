"""双通道输出:摘要给 LLM,完整 payload 写产物文件。

P1 协议化重构:
- 调用 emit(summary, payload) 后,自动写 $SCRIPTS_OUTPUT_DIR/{prefix}{skill}_{ts}.json
- 同时 print <output ...>...</output> 标签给 Termux stdout
- 旧脚本 print(json.dumps(...)) 不受影响,降级路径照旧工作

协议标签格式:
  <output status="ok|error|warn" truncate="true|false" total="NNB" path="files://..." format="json" error="...">
  {summary}
  </output>

约定:
- 调用 emit() 后 stdout 会有 1 个 <output> 标签(LLM 看到)
- 产物文件在 $SCRIPTS_OUTPUT_DIR(默认 /data/data/com.example.chat/files/scripts-output)
- 文件名:{prefix}{skillId}_{ts}_{nano}.json(前缀 script_,便于 janitor 清理)

使用示例:
  from output import emit
  emit("上海当前天气:多云 18°C,湿度 65%",
       {"city": "上海", "temp": 18, "weather": "多云", "humidity": 65,
        "hourly": [...]})
"""
import json
import os
import sys
import time
from datetime import datetime

# Android 端产物目录(由 app 注入环境变量 SCRIPTS_OUTPUT_DIR)
SCRIPTS_OUTPUT_DIR = os.environ.get(
    "SCRIPTS_OUTPUT_DIR",
    "/data/data/com.example.chat/files/scripts-output",
)

# 文件名前缀(便于 janitor 按前缀清理)
ARTIFACT_PREFIX = "script_"


def _resolve_skill_id() -> str:
    """从环境变量 SKILL_ID 读取,fallback 'unknown'。"""
    return os.environ.get("SKILL_ID", "unknown")


def _now_filename(skill_id: str, ext: str = "json") -> str:
    """生成唯一文件名: {prefix}{skill}_{ts}_{nano}.{ext}"""
    ts = datetime.now().strftime("%Y%m%d_%H%M%S")
    nano = str(time.time_ns())[-6:]
    # 防御性:skill_id 只允许字母数字下划线
    safe = "".join(c if c.isalnum() or c == "_" else "_" for c in skill_id)[:32]
    return f"{ARTIFACT_PREFIX}{safe}_{ts}_{nano}.{ext}"


def _write_artifact(skill_id: str, ext: str, content: str) -> str:
    """落盘产物,返回相对路径(scripts-output/{fileName})。失败抛 IOError。"""
    file_name = _now_filename(skill_id, ext)
    file_path = os.path.join(SCRIPTS_OUTPUT_DIR, file_name)
    os.makedirs(SCRIPTS_OUTPUT_DIR, exist_ok=True)
    with open(file_path, "w", encoding="utf-8") as f:
        f.write(content)
    return f"scripts-output/{file_name}"


def _truncate_summary(text: str, max_chars: int) -> tuple:
    """截断摘要,返回 (summary, truncated)"""
    if len(text) <= max_chars:
        return text, False
    head = text[:max_chars]
    return f"{head}\n[…输出已截断,完整数据见产物文件 path。]", True


def emit(
    human_summary: str,
    payload: dict | list | None = None,
    *,
    max_summary_chars: int = 1500,
    status: str = "ok",
    error: str | None = None,
) -> None:
    """双通道输出。

    Args:
        human_summary: 给人(和 LLM)读的摘要,长度会被 max_summary_chars 截断
        payload: 完整数据(可被 JSON 序列化),落盘用;可为 None 表示无产物
        max_summary_chars: 摘要硬上限,默认 1500 字符
        status: "ok" | "error" | "warn"
        error: 错误信息(协议层用)

    输出:
      - 落盘到 $SCRIPTS_OUTPUT_DIR(若 payload 非 None 且落盘成功)
      - print <output ...>{summary}</output> 标签到 stdout
    """
    skill_id = _resolve_skill_id()
    full = ""
    rel_path = ""

    # 1) 落盘(若 payload 非 None)
    if payload is not None:
        try:
            full = json.dumps(payload, ensure_ascii=False, indent=2)
            rel_path = _write_artifact(skill_id, "json", full)
        except Exception as e:
            # 落盘失败:降级,把错误打到 stderr,后续走 freeform 路径
            print(f"<!-- 产物落盘失败:{e} -->", file=sys.stderr)
            rel_path = ""

    # 2) 摘要截断
    summary, truncated = _truncate_summary(human_summary, max_summary_chars)

    # 3) 构造协议标签
    attrs = [
        f'status="{status}"',
        f'truncate="{str(truncated).lower()}"',
        f'total="{len(full.encode("utf-8"))}B"' if full else 'total="0B"',
    ]
    if rel_path:
        attrs.append(f'path="files://{rel_path}"')
        attrs.append('format="json"')
    if error:
        # 用双引号转义
        safe_error = error.replace('"', "&quot;").replace("<", "&lt;")
        attrs.append(f'error="{safe_error}"')

    print(f"<output {' '.join(attrs)}>\n{summary}\n</output>")


def emit_error(error_message: str, *, status: str = "error") -> None:
    """便捷:打印错误协议标签,无 payload。

    Usage:
      emit_error("API 返回 429: rate limit")
    """
    print(f'<output status="{status}" truncate="false" total="0B" error="{error_message}">\n{error_message}\n</output>')


if __name__ == "__main__":
    # self-test
    emit(
        "测试摘要:北京天气晴 25°C",
        {
            "city": "北京",
            "temp": 25,
            "weather": "晴",
            "hourly": [{"t": "14:00", "t2": 26}, {"t": "15:00", "t2": 27}],
        },
    )
    emit_error("API 返回 429: rate limit")

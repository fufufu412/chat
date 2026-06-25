"""双通道输出:摘要给 LLM,完整 payload 写产物文件。

P1 协议化重构:
- 调用 emit(summary, payload) 后,自动写 $SCRIPTS_OUTPUT_DIR/{prefix}{skill}_{ts}.json
- 同时 print <output ...>...</output> 标签给 Termux stdout
- 旧脚本 print(json.dumps(...)) 不受影响,降级路径照旧工作

协议标签格式:
  <output status="ok|error|warn" truncate="true|false" total="NNB" path="files://..." format="json" error="...">
  {summary}
  </output>

产物传输机制(解决 Termux 沙箱无法写 /data/data 的问题):
- Termux 进程不能写 Android app 私有目录,产物先写到 Termux 端 $HOME/.chatapp_output/
- 落盘成功后,output.py 在 stdout 末尾额外打一行
    <ARTIFACT_B64 name="script_xxx.json" size="N">base64_content</ARTIFACT_B64>
- Android 端 TermuxTool.formatOutcome() 拦截该块,base64 解码后写到
    filesDir/scripts-output/{name},然后从 result 文本中整段删除(不污染 LLM 上下文)
- <output path="files://..."> 标签里的 path 仍然是 Android 端相对路径(LLM 看到的是
    有效地址),UI 通过 File(absolutePath) 打开产物

约定:
- 调用 emit() 后 stdout 会有 1 个 <output> 标签(LLM 看到) + 0~1 个 <ARTIFACT_B64> 块
- 产物文件在 $SCRIPTS_OUTPUT_DIR(默认 Termux 端 $HOME/.chatapp_output/,
  由 app 通过 EnvLoader 注入 SCRIPTS_OUTPUT_DIR 环境变量改写)
- 文件名:{prefix}{skillId}_{ts}_{nano}.json(前缀 script_,便于 janitor 清理)

使用示例:
  from output import emit
  emit("上海当前天气:多云 18°C,湿度 65%",
       {"city": "上海", "temp": 18, "weather": "多云", "humidity": 65,
        "hourly": [...]})
"""
import base64
import json
import os
import sys
import time
from datetime import datetime

# Termux 端可写目录(由 app 注入环境变量 SCRIPTS_OUTPUT_DIR 改写)。
# 默认放 Termux 的 $HOME/.chatapp_output/(Termux 用户对自家 home 有写权限),
# 避免直接落到 /data/data/<android-app>/(SELinux 沙箱会拒绝)。
# Android 端 TermuxTool 会在跑后通过 stdout 中的 <ARTIFACT_B64> 块把产物拉回 filesDir。
SCRIPTS_OUTPUT_DIR = os.environ.get(
    "SCRIPTS_OUTPUT_DIR",
    os.path.expanduser("~/.chatapp_output/"),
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


def _write_artifact(skill_id: str, ext: str, content: str) -> tuple:
    """落盘产物,返回 (相对路径, 文件名)。失败抛 IOError。

    返回值:
      - rel_path:   "scripts-output/{fileName}" 协议层用,无关实际目录
      - file_name:  仅文件名,供 Android 端 <ARTIFACT_B64 name="..."> 使用
    """
    file_name = _now_filename(skill_id, ext)
    file_path = os.path.join(SCRIPTS_OUTPUT_DIR, file_name)
    os.makedirs(SCRIPTS_OUTPUT_DIR, exist_ok=True)
    with open(file_path, "w", encoding="utf-8") as f:
        f.write(content)
    return f"scripts-output/{file_name}", file_name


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
    artifact_name = ""

    # 1) 落盘(若 payload 非 None)
    if payload is not None:
        try:
            full = json.dumps(payload, ensure_ascii=False, indent=2)
            rel_path, artifact_name = _write_artifact(skill_id, "json", full)
            # 通过 stdout 把产物 base64 传给 Android 端,
            # TermuxTool.formatOutcome 会拦截并写到 filesDir/scripts-output/。
            # 失败不致命:Android 端会回退到 ObservationEnricher 的兜底路径。
            try:
                b64 = base64.b64encode(full.encode("utf-8")).decode("ascii")
                sys.stdout.flush()
                # 写在 <output> 标签之后,Android 端会从 result 文本中删掉整个块
                print(f'<ARTIFACT_B64 name="{artifact_name}" size="{len(full.encode("utf-8"))}">{b64}</ARTIFACT_B64>')
            except Exception as b64_err:
                # b64 输出失败不影响主流程,产物已在 Termux 端存在
                print(f"<!-- ARTIFACT_B64 输出失败:{b64_err} -->", file=sys.stderr)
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

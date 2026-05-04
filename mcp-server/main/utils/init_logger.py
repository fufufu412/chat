import logging
import sys
from colorama import init, Fore, Back, Style

init(autoreset=True)


class ColoredFormatter(logging.Formatter):
    """彩色日志格式化器"""

    # 定义颜色映射
    COLORS = {
        'DEBUG': Fore.CYAN,  # 调试信息用青色
        'INFO': Fore.GREEN,  # 信息用绿色
        'WARNING': Fore.YELLOW,  # 警告用黄色
        'ERROR': Fore.RED,  # 错误用红色
        'CRITICAL': Fore.RED + Back.WHITE + Style.BRIGHT  # 严重错误用红字白底加亮
    }

    def format(self, record):
        # 保存原始级别名
        orig_levelname = record.levelname
        orig_msg = record.msg

        # 为级别名添加颜色
        if record.levelname in self.COLORS:
            # 给级别名添加颜色
            colored_levelname = f"{self.COLORS[record.levelname]}{record.levelname}{Style.RESET_ALL}"
            record.levelname = colored_levelname

            # 可选：给整个消息添加对应的颜色（但会覆盖文件名的颜色）
            # colored_msg = f"{self.COLORS[record.levelname]}{record.msg}{Style.RESET_ALL}"
            # record.msg = colored_msg

        # 给文件名添加颜色（浅蓝色）
        record.filename = f"{Fore.LIGHTBLUE_EX}{record.filename}{Style.RESET_ALL}"

        # 格式化消息
        result = super().format(record)

        # 恢复原始值（避免影响其他处理器）
        record.levelname = orig_levelname
        record.msg = orig_msg

        return result


def setup_logging():
    """配置日志系统，使输出更清晰（彩色版）"""
    # 移除所有现有的处理器
    root_logger = logging.getLogger()
    for handler in root_logger.handlers[:]:
        root_logger.removeHandler(handler)

    # 创建控制台处理器（彩色）
    console_handler = logging.StreamHandler(sys.stdout)
    console_handler.setLevel(logging.INFO)

    # 控制台格式 - 使用彩色格式化器
    console_formatter = ColoredFormatter(
        '[%(asctime)s] %(levelname)s [%(filename)s:%(lineno)d]: %(message)s',
        datefmt='%H:%M:%S'
    )
    console_handler.setFormatter(console_formatter)

    # 添加处理器
    root_logger.addHandler(console_handler)
    root_logger.setLevel(logging.INFO)

    return root_logger
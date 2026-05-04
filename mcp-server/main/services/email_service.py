"""
邮件服务模块
负责发送电子邮件，支持多种附件类型
"""
import os
import smtplib
import mimetypes
from email.mime.audio import MIMEAudio
from email.mime.image import MIMEImage
from email.mime.text import MIMEText
from email.mime.multipart import MIMEMultipart
from email.mime.application import MIMEApplication
from email.header import Header
from typing import Dict, Any, Optional, List, Union
from mcp.server.fastmcp.utilities.logging import get_logger

logger = get_logger(__name__)


class EmailSender:
    """通用邮件发送器 (支持多种文件类型附件)"""
    
    _instance: Optional['EmailSender'] = None
    
    def __new__(cls) -> 'EmailSender':
        if cls._instance is None:
            cls._instance = super().__new__(cls)
        return cls._instance
    
    def __init__(self):
        # 从环境变量读取 SMTP 配置
        self.smtp_server = os.getenv("SMTP_SERVER", "smtp.qq.com")
        self.smtp_port = int(os.getenv("SMTP_PORT", "587"))  # TLS 端口
        self.sender_email = os.getenv("SENDER_EMAIL")
        self.sender_password = os.getenv("SENDER_PASSWORD")  # SMTP 授权码
        
        if not self.sender_email or not self.sender_password:
            logger.warning("未配置 SMTP 环境变量，邮件发送功能将不可用")
    
    def send_email(
            self,
            to_email: str,
            subject: str,
            content: str,
            cc_emails: Optional[List[str]] = None,
            is_html: bool = False,
            attachments: Optional[Union[str, List[str]]] = None
    ) -> Dict[str, Any]:
        """
        发送邮件
        
        Args:
            to_email: 收件人邮箱
            subject: 邮件主题
            content: 邮件内容
            cc_emails: 抄送邮箱列表
            is_html: 是否为 HTML 格式
            attachments: 附件文件路径列表
            
        Returns:
            发送结果字典
        """
        try:
            if not self.sender_email or not self.sender_password:
                return {
                    "success": False,
                    "message": "SMTP 配置缺失，请设置环境变量：SENDER_EMAIL, SENDER_PASSWORD"
                }
            
            # 创建多部分邮件对象
            msg = MIMEMultipart()
            msg['From'] = self.sender_email
            msg['To'] = to_email
            msg['Subject'] = Header(subject, 'utf-8')
            
            # 添加抄送
            if cc_emails:
                msg['Cc'] = ', '.join(cc_emails)
                recipients = [to_email] + cc_emails
            else:
                recipients = [to_email]
            
            # 添加邮件正文
            content_type = 'html' if is_html else 'plain'
            body = MIMEText(content, content_type, 'utf-8')
            msg.attach(body)
            
            # 处理单个附件或多个附件的情况
            attachment_list = []
            if attachments:
                if isinstance(attachments, str):
                    attachment_list = [attachments]
                else:
                    attachment_list = attachments
            
            # 添加附件
            if attachment_list:
                for file_path in attachment_list:
                    if os.path.exists(file_path):
                        self._attach_file(msg, file_path)
                    else:
                        logger.warning(f"附件文件不存在：{file_path}")
            
            # 连接 SMTP 服务器并发送
            if self.smtp_port == 465:
                # SSL 连接
                server = smtplib.SMTP_SSL(self.smtp_server, self.smtp_port)
            else:
                # TLS 连接
                server = smtplib.SMTP(self.smtp_server, self.smtp_port)
                server.starttls()
            
            server.login(self.sender_email, self.sender_password)
            server.send_message(msg)
            server.quit()
            
            logger.info(f"邮件发送成功 - 收件人：{to_email}, 主题：{subject}")
            
            return {
                "success": True,
                "message": f"邮件已成功发送到 {to_email}",
                "data": {
                    "to_email": to_email,
                    "subject": subject,
                    "recipients_count": len(recipients)
                }
            }
        
        except smtplib.SMTPAuthenticationError as e:
            error_msg = f"SMTP 认证失败：{str(e)}"
            logger.error(error_msg)
            return {"success": False, "message": error_msg}
        except smtplib.SMTPConnectError as e:
            error_msg = f"SMTP 服务器连接失败：{str(e)}"
            logger.error(error_msg)
            return {"success": False, "message": error_msg}
        except Exception as e:
            error_msg = f"邮件发送失败：{str(e)}"
            logger.error(error_msg)
            return {"success": False, "message": error_msg}
    
    def _attach_file(self, msg: MIMEMultipart, file_path: str):
        """
        根据文件类型添加附件
        
        Args:
            msg: 邮件对象
            file_path: 文件路径
        """
        try:
            # 获取文件名
            filename = os.path.basename(file_path)
            
            # 根据文件类型选择合适的 MIME 类型
            content_type, encoding = mimetypes.guess_type(file_path)
            if content_type is None:
                content_type = 'application/octet-stream'
            
            with open(file_path, 'rb') as file:
                file_data = file.read()
                
                # 根据文件类型创建不同的附件对象
                if content_type.startswith('image/'):
                    # 图片附件
                    part = MIMEImage(file_data)
                elif content_type.startswith('audio/'):
                    # 音频附件
                    part = MIMEAudio(file_data)
                elif content_type.startswith('text/'):
                    # 文本附件
                    main_type, sub_type = content_type.split('/')
                    part = MIMEText(file_data.decode('utf-8'), _subtype=sub_type, _charset='utf-8')
                else:
                    # 其他类型附件
                    part = MIMEApplication(file_data)
                
                # 设置附件头信息
                part.add_header(
                    'Content-Disposition',
                    'attachment',
                    filename=Header(filename, 'utf-8').encode()
                )
                
                msg.attach(part)
                logger.info(f"已添加附件：{filename} (MIME 类型：{content_type})")
        
        except Exception as e:
            logger.error(f"添加附件失败 {file_path}: {e}")
            raise


# 全局单例访问函数
def get_email_sender() -> EmailSender:
    """获取邮件发送器单例"""
    return EmailSender()

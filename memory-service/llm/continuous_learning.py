"""
FastText 持续学习系统 - 完全解耦、非侵入式

功能：
1. 错误样本收集器 - 拦截 API 响应，记录错误
2. 定时训练器 - 每天凌晨 3 点自动强化训练
3. 模型热更新 - 无需重启服务
4. 监控面板 - 查看统计和手动触发训练

设计原则：
- 完全不修改现有搜索逻辑
- 通过中间件拦截响应
- 按日期分文件存储错误样本
- 自动备份旧模型
"""
import logging
import os
import json
import time
from datetime import datetime, timedelta
from pathlib import Path
from typing import Dict, Any, List, Optional
from apscheduler.schedulers.background import BackgroundScheduler

logger = logging.getLogger(__name__)


class ErrorSampleCollector:
    """
    错误样本收集器
    
    功能：
    - 记录 FastText 识别错误的样本
    - 按日期分文件存储 (JSONL 格式)
    - 自动去重
    """
    
    def __init__(self, error_log_dir: str = None):
        """
        Args:
            error_log_dir: 错误日志目录
        """
        self.error_log_dir = error_log_dir or str(
            Path(__file__).parent.parent / "data" / "intent_errors"
        )
        os.makedirs(self.error_log_dir, exist_ok=True)
        
        logger.info(f"ErrorSampleCollector initialized: {self.error_log_dir}")
    
    def _get_today_file(self) -> str:
        """获取今天的错误日志文件路径"""
        today = datetime.now().strftime("%Y-%m-%d")
        return os.path.join(self.error_log_dir, f"errors_{today}.jsonl")
    
    def record_error(
        self,
        query: str,
        predicted_intent: str,
        correct_intent: str,
        user_id: str = "unknown",
        metadata: Dict[str, Any] = None
    ):
        """
        记录错误样本
        
        Args:
            query: 用户查询
            predicted_intent: FastText 预测的意图
            correct_intent: 正确的意图（由用户反馈或 LLM 纠正）
            user_id: 用户 ID
            metadata: 额外元数据
        """
        error_record = {
            "timestamp": datetime.now().isoformat(),
            "query": query,
            "predicted": predicted_intent,
            "correct": correct_intent,
            "user_id": user_id,
            "metadata": metadata or {}
        }
        
        # 写入 JSONL 文件
        today_file = self._get_today_file()
        with open(today_file, 'a', encoding='utf-8') as f:
            f.write(json.dumps(error_record, ensure_ascii=False) + '\n')
        
        logger.debug(
            f"Error recorded: query='{query}', "
            f"predicted={predicted_intent}, correct={correct_intent}"
        )
    
    def get_all_errors(self, days: int = 7) -> List[Dict[str, Any]]:
        """
        获取最近 N 天的所有错误样本
        
        Args:
            days: 获取最近多少天的数据
        
        Returns:
            错误样本列表
        """
        errors = []
        today = datetime.now()
        
        for i in range(days):
            date = today - timedelta(days=i)
            date_str = date.strftime("%Y-%m-%d")
            error_file = os.path.join(self.error_log_dir, f"errors_{date_str}.jsonl")
            
            if os.path.exists(error_file):
                with open(error_file, 'r', encoding='utf-8') as f:
                    for line in f:
                        if line.strip():
                            errors.append(json.loads(line))
        
        logger.info(f"Loaded {len(errors)} error samples from last {days} days")
        return errors
    
    def get_error_stats(self, days: int = 7) -> Dict[str, Any]:
        """
        获取错误统计信息
        
        Args:
            days: 统计最近多少天
        
        Returns:
            统计信息
        """
        errors = self.get_all_errors(days)
        
        if not errors:
            return {
                "total_errors": 0,
                "error_rate": "0%",
                "most_common_errors": [],
                "period_days": days
            }
        
        # 统计错误类型
        error_types = {}
        for error in errors:
            key = f"{error['predicted']} -> {error['correct']}"
            error_types[key] = error_types.get(key, 0) + 1
        
        # 最常见的错误
        most_common = sorted(
            error_types.items(),
            key=lambda x: x[1],
            reverse=True
        )[:10]
        
        return {
            "total_errors": len(errors),
            "error_types": dict(most_common),
            "most_common_errors": most_common,
            "period_days": days,
            "date_range": {
                "from": (datetime.now() - timedelta(days=days)).strftime("%Y-%m-%d"),
                "to": datetime.now().strftime("%Y-%m-%d")
            }
        }


class ModelTrainer:
    """
    模型训练器
    
    功能：
    - 从错误样本生成训练数据
    - 训练新的 FastText 模型
    - 备份旧模型
    - 热更新模型
    """
    
    def __init__(
        self,
        model_path: str = None,
        error_collector: ErrorSampleCollector = None
    ):
        """
        Args:
            model_path: 当前模型路径
            error_collector: 错误样本收集器
        """
        self.model_path = model_path or str(
            Path(__file__).parent.parent / "models" / "intent_classifier.bin"
        )
        self.error_collector = error_collector or ErrorSampleCollector()
        self.model = None
        
        # 加载当前模型
        self._load_current_model()
    
    def _load_current_model(self):
        """加载当前模型"""
        try:
            try:
                import fasttext
            except ImportError:
                import fasttext_wheel as fasttext
            
            if os.path.exists(self.model_path):
                self.model = fasttext.load_model(self.model_path)
                logger.info(f"Current model loaded: {self.model_path}")
        except Exception as e:
            logger.error(f"Failed to load current model: {e}")
    
    def prepare_training_data(self, days: int = 7) -> str:
        """
        准备训练数据
        
        合并：
        1. 原始训练数据
        2. 最近 N 天的错误样本（纠正后）
        
        Args:
            days: 使用最近多少天的错误样本
        
        Returns:
            训练数据文件路径
        """
        training_lines = []
        
        # 1. 加载原始训练数据
        original_data_path = str(
            Path(__file__).parent.parent / "models" / "intent_training_data_large.txt"
        )
        if os.path.exists(original_data_path):
            with open(original_data_path, 'r', encoding='utf-8') as f:
                original_lines = f.readlines()
                training_lines.extend(original_lines)
            logger.info(f"Loaded {len(original_lines)} original training samples")
        
        # 2. 加载错误样本（纠正后）
        errors = self.error_collector.get_all_errors(days)
        error_samples = 0
        
        for error in errors:
            # 使用正确的意图生成训练样本
            correct_intent = error['correct']
            query = error['query']
            training_lines.append(f"__label__{correct_intent} {query}\n")
            error_samples += 1
        
        logger.info(f"Added {error_samples} error correction samples")
        
        # 3. 去重（相同的 query+label 只保留一次）
        unique_lines = list(set(training_lines))
        logger.info(f"Total unique training samples: {len(unique_lines)}")
        
        # 4. 写入临时训练文件
        temp_training_path = str(
            Path(__file__).parent.parent / "models" / "temp_training_data.txt"
        )
        with open(temp_training_path, 'w', encoding='utf-8') as f:
            f.writelines(unique_lines)
        
        return temp_training_path
    
    def train_new_model(self, days: int = 7) -> Dict[str, Any]:
        """
        训练新模型
        
        Args:
            days: 使用最近多少天的错误样本
        
        Returns:
            训练结果
        """
        logger.info("="*60)
        logger.info("Starting model retraining...")
        logger.info("="*60)
        
        try:
            try:
                import fasttext
            except ImportError:
                import fasttext_wheel as fasttext
            
            # 1. 准备训练数据
            training_data_path = self.prepare_training_data(days)
            
            # 2. 备份旧模型
            backup_path = self._backup_model()
            
            # 3. 训练新模型
            logger.info("Training new model...")
            new_model = fasttext.train_supervised(
                input=training_data_path,
                lr=0.5,
                epoch=25,
                wordNgrams=2,
                dim=50,
                loss='softmax'
            )
            
            # 4. 评估新模型
            n_samples, precision, recall = new_model.test(training_data_path)
            f1 = 2 * precision * recall / (precision + recall) if (precision + recall) > 0 else 0
            
            logger.info(f"New model trained: precision={precision:.3f}, recall={recall:.3f}, f1={f1:.3f}")
            
            # 5. 保存新模型
            new_model_path = self.model_path + ".new"
            new_model.save_model(new_model_path)
            
            # 6. 热更新（替换旧模型）
            self._hot_update_model(new_model_path, backup_path)
            
            # 7. 清理临时文件
            if os.path.exists(training_data_path):
                os.remove(training_data_path)
            
            result = {
                "success": True,
                "training_samples": n_samples,
                "precision": precision,
                "recall": recall,
                "f1": f1,
                "error_samples_used": len(self.error_collector.get_all_errors(days)),
                "backup_path": backup_path,
                "timestamp": datetime.now().isoformat()
            }
            
            logger.info(f"Model retraining completed successfully!")
            logger.info("="*60)
            
            return result
            
        except Exception as e:
            logger.error(f"Model retraining failed: {e}", exc_info=True)
            return {
                "success": False,
                "error": str(e),
                "timestamp": datetime.now().isoformat()
            }
    
    def _backup_model(self) -> str:
        """备份当前模型"""
        if not os.path.exists(self.model_path):
            return None
        
        timestamp = datetime.now().strftime("%Y%m%d_%H%M%S")
        backup_path = f"{self.model_path}.backup_{timestamp}"
        
        import shutil
        shutil.copy2(self.model_path, backup_path)
        logger.info(f"Model backed up to: {backup_path}")
        
        return backup_path
    
    def _hot_update_model(self, new_model_path: str, backup_path: str):
        """
        热更新模型
        
        原子操作：
        1. 加载新模型验证
        2. 替换旧模型
        3. 重新加载
        
        Args:
            new_model_path: 新模型路径
            backup_path: 备份路径
        """
        try:
            try:
                import fasttext
            except ImportError:
                import fasttext_wheel as fasttext
            
            # 1. 验证新模型
            logger.info("Validating new model...")
            test_model = fasttext.load_model(new_model_path)
            
            # 2. 替换旧模型
            logger.info("Replacing old model...")
            import shutil
            shutil.move(new_model_path, self.model_path)
            
            # 3. 重新加载模型
            self.model = test_model
            logger.info("Model hot-update completed successfully!")
            
        except Exception as e:
            logger.error(f"Hot update failed: {e}")
            # 恢复备份
            if backup_path and os.path.exists(backup_path):
                import shutil
                shutil.copy2(backup_path, self.model_path)
                logger.info("Restored from backup")
            raise
    
    def get_model_info(self) -> Dict[str, Any]:
        """获取模型信息"""
        if not os.path.exists(self.model_path):
            return {"exists": False}
        
        stat = os.stat(self.model_path)
        return {
            "exists": True,
            "path": self.model_path,
            "size_mb": stat.st_size / (1024 * 1024),
            "last_modified": datetime.fromtimestamp(stat.st_mtime).isoformat(),
            "backups": self._list_backups()
        }
    
    def _list_backups(self) -> List[str]:
        """列出所有模型备份"""
        model_dir = os.path.dirname(self.model_path)
        backups = []
        
        for filename in os.listdir(model_dir):
            if filename.startswith("intent_classifier.bin.backup_"):
                filepath = os.path.join(model_dir, filename)
                stat = os.stat(filepath)
                backups.append({
                    "path": filepath,
                    "size_mb": stat.st_size / (1024 * 1024),
                    "created": datetime.fromtimestamp(stat.st_mtime).isoformat()
                })
        
        return sorted(backups, key=lambda x: x['created'], reverse=True)


class ContinuousLearningScheduler:
    """
    持续学习调度器
    
    功能：
    - 每天凌晨 3 点自动训练
    - 提供手动触发接口
    - 记录训练历史
    """
    
    def __init__(
        self,
        trainer: ModelTrainer = None,
        error_collector: ErrorSampleCollector = None
    ):
        """
        Args:
            trainer: 模型训练器
            error_collector: 错误样本收集器
        """
        self.trainer = trainer or ModelTrainer()
        self.error_collector = error_collector or ErrorSampleCollector()
        self.scheduler = BackgroundScheduler()
        self.training_history = []
        
        # 存储训练历史到文件
        self.history_file = str(
            Path(__file__).parent.parent / "data" / "training_history.json"
        )
        os.makedirs(os.path.dirname(self.history_file), exist_ok=True)
        
        # 加载历史
        self._load_history()
        
        # 启动定时任务
        self._start_scheduler()
        
        logger.info("ContinuousLearningScheduler initialized")
    
    def _start_scheduler(self):
        """启动定时调度器"""
        # 每天凌晨 3 点执行训练
        self.scheduler.add_job(
            self._scheduled_training,
            'cron',
            hour=3,
            minute=0,
            id='daily_intent_training',
            name='Daily FastText Intent Model Retraining'
        )
        
        self.scheduler.start()
        logger.info("Scheduler started: Daily training at 03:00 AM")
    
    def _scheduled_training(self):
        """定时训练任务"""
        logger.info("="*60)
        logger.info("SCHEDULED: Starting daily model retraining...")
        logger.info("="*60)
        
        result = self.trainer.train_new_model(days=7)
        self._record_training(result)
    
    def trigger_training(self, days: int = 7) -> Dict[str, Any]:
        """
        手动触发训练
        
        Args:
            days: 使用最近多少天的错误样本
        
        Returns:
            训练结果
        """
        logger.info("MANUAL: Triggering model retraining...")
        result = self.trainer.train_new_model(days)
        self._record_training(result)
        return result
    
    def _record_training(self, result: Dict[str, Any]):
        """记录训练历史"""
        self.training_history.append(result)
        
        # 只保留最近 100 次
        if len(self.training_history) > 100:
            self.training_history = self.training_history[-100:]
        
        # 保存到文件
        with open(self.history_file, 'w', encoding='utf-8') as f:
            json.dump(self.training_history, f, ensure_ascii=False, indent=2)
    
    def _load_history(self):
        """加载训练历史"""
        if os.path.exists(self.history_file):
            with open(self.history_file, 'r', encoding='utf-8') as f:
                self.training_history = json.load(f)
            logger.info(f"Loaded {len(self.training_history)} training records")
    
    def get_status(self) -> Dict[str, Any]:
        """获取系统状态"""
        return {
            "model_info": self.trainer.get_model_info(),
            "error_stats": self.error_collector.get_error_stats(days=7),
            "training_history": self.training_history[-10:],  # 最近 10 次
            "scheduler": {
                "next_run": self._get_next_run_time(),
                "is_running": self.scheduler.running
            }
        }
    
    def _get_next_run_time(self) -> str:
        """获取下次运行时间"""
        jobs = self.scheduler.get_jobs()
        if jobs:
            return jobs[0].next_run_time.isoformat()
        return "Unknown"
    
    def shutdown(self):
        """关闭调度器"""
        self.scheduler.shutdown()
        logger.info("Scheduler shutdown")


# 全局单例
_error_collector = None
_scheduler = None


def get_error_collector() -> ErrorSampleCollector:
    """获取错误收集器单例"""
    global _error_collector
    if _error_collector is None:
        _error_collector = ErrorSampleCollector()
    return _error_collector


def get_learning_scheduler() -> ContinuousLearningScheduler:
    """获取学习调度器单例"""
    global _scheduler
    if _scheduler is None:
        _scheduler = ContinuousLearningScheduler()
    return _scheduler

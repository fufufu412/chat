"""
持续学习监控 API

提供：
- 查看错误样本统计
- 手动触发训练
- 查看模型信息
- 查看训练历史
"""
import logging
from typing import Dict, Any

from fastapi import APIRouter, HTTPException
from pydantic import BaseModel, Field

from llm.continuous_learning import (
    get_error_collector,
    get_learning_scheduler
)

logger = logging.getLogger(__name__)

router = APIRouter(prefix="/api/v1/learning", tags=["continuous-learning"])


# ── Response Models ─────────────────────────────────────────────────────────

class TrainingRequest(BaseModel):
    """手动触发训练请求"""
    days: int = Field(default=7, ge=1, le=30, description="使用最近多少天的错误样本")


class TrainingResponse(BaseModel):
    """训练结果响应"""
    success: bool
    message: str
    result: Dict[str, Any] = None


class SystemStatusResponse(BaseModel):
    """系统状态响应"""
    success: bool
    status: Dict[str, Any]


# ── Endpoints ───────────────────────────────────────────────────────────────

@router.get("/status", response_model=SystemStatusResponse)
async def get_system_status():
    """
    获取持续学习系统状态
    
    返回：
    - 模型信息
    - 错误统计
    - 训练历史
    - 调度器状态
    """
    try:
        scheduler = get_learning_scheduler()
        status = scheduler.get_status()
        
        return SystemStatusResponse(
            success=True,
            status=status
        )
    except Exception as e:
        logger.error(f"Failed to get system status: {e}")
        raise HTTPException(status_code=500, detail=str(e))


@router.post("/train", response_model=TrainingResponse)
async def trigger_training(request: TrainingRequest = None):
    """
    手动触发模型训练
    
    Args:
        days: 使用最近多少天的错误样本（默认 7 天）
    
    Returns:
        训练结果
    """
    try:
        days = request.days if request else 7
        
        scheduler = get_learning_scheduler()
        result = scheduler.trigger_training(days=days)
        
        if result.get("success"):
            return TrainingResponse(
                success=True,
                message=f"训练成功！使用了 {result.get('error_samples_used', 0)} 个错误样本",
                result=result
            )
        else:
            return TrainingResponse(
                success=False,
                message=f"训练失败: {result.get('error', 'Unknown error')}",
                result=result
            )
    except Exception as e:
        logger.error(f"Training failed: {e}")
        raise HTTPException(status_code=500, detail=str(e))


@router.get("/errors/stats")
async def get_error_stats(days: int = 7):
    """
    获取错误样本统计
    
    Args:
        days: 统计最近多少天
    
    Returns:
        错误统计信息
    """
    try:
        collector = get_error_collector()
        stats = collector.get_error_stats(days)
        
        return {
            "success": True,
            "stats": stats
        }
    except Exception as e:
        logger.error(f"Failed to get error stats: {e}")
        raise HTTPException(status_code=500, detail=str(e))


@router.get("/errors/samples")
async def get_error_samples(days: int = 7, limit: int = 100):
    """
    获取错误样本列表
    
    Args:
        days: 获取最近多少天的样本
        limit: 返回样本数量限制
    
    Returns:
        错误样本列表
    """
    try:
        collector = get_error_collector()
        errors = collector.get_all_errors(days)
        
        # 限制返回数量
        errors = errors[:limit]
        
        return {
            "success": True,
            "total": len(errors),
            "samples": errors
        }
    except Exception as e:
        logger.error(f"Failed to get error samples: {e}")
        raise HTTPException(status_code=500, detail=str(e))


@router.get("/model/info")
async def get_model_info():
    """
    获取模型信息
    
    Returns:
        模型详细信息
    """
    try:
        scheduler = get_learning_scheduler()
        model_info = scheduler.trainer.get_model_info()
        
        return {
            "success": True,
            "model": model_info
        }
    except Exception as e:
        logger.error(f"Failed to get model info: {e}")
        raise HTTPException(status_code=500, detail=str(e))


@router.post("/model/revert")
async def revert_to_backup(backup_index: int = 0):
    """
    恢复到之前的模型备份
    
    Args:
        backup_index: 备份索引（0=最新备份）
    
    Returns:
        恢复结果
    """
    try:
        scheduler = get_learning_scheduler()
        trainer = scheduler.trainer
        
        # 获取备份列表
        backups = trainer._list_backups()
        
        if not backups:
            return {
                "success": False,
                "message": "没有可用的备份"
            }
        
        if backup_index >= len(backups):
            return {
                "success": False,
                "message": f"备份索引超出范围，可用备份数: {len(backups)}"
            }
        
        # 恢复备份
        import shutil
        backup_path = backups[backup_index]['path']
        shutil.copy2(backup_path, trainer.model_path)
        
        # 重新加载模型
        trainer._load_current_model()
        
        return {
            "success": True,
            "message": f"已恢复到备份: {backup_path}",
            "backup": backups[backup_index]
        }
    except Exception as e:
        logger.error(f"Failed to revert model: {e}")
        raise HTTPException(status_code=500, detail=str(e))

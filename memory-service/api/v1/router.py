"""
API v1 Router
"""
from fastapi import APIRouter

from api.v1.endpoints import memory

api_router = APIRouter()

api_router.include_router(memory.router)

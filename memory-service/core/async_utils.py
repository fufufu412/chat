"""
Async utilities for running blocking operations in thread pools
"""
import asyncio
from concurrent.futures import ThreadPoolExecutor
from functools import wraps
from typing import Any, Callable, Optional


# Global thread pool executor
_executor: Optional[ThreadPoolExecutor] = None


def get_executor(max_workers: int = 10) -> ThreadPoolExecutor:
    """Get or create the global thread pool executor."""
    global _executor
    if _executor is None:
        _executor = ThreadPoolExecutor(max_workers=max_workers)
    return _executor


def shutdown_executor():
    """Shutdown the global thread pool executor."""
    global _executor
    if _executor:
        _executor.shutdown(wait=True)
        _executor = None


async def run_sync(sync_func: Callable, *args, **kwargs) -> Any:
    """
    Run a synchronous function in a thread pool.
    
    This prevents blocking the event loop and allows other requests to be processed.
    
    Usage:
        # Instead of: result = sync_function(arg1, arg2)
        # Use: result = await run_sync(sync_function, arg1, arg2)
    
    Args:
        sync_func: The synchronous function to run
        *args: Positional arguments for the function
        **kwargs: Keyword arguments for the function
    
    Returns:
        The result of the synchronous function
    """
    loop = asyncio.get_event_loop()
    executor = get_executor()
    
    # Run the blocking function in a thread pool
    return await loop.run_in_executor(executor, lambda: sync_func(*args, **kwargs))


def async_wrapper(sync_func: Callable) -> Callable:
    """
    Decorator to wrap a synchronous function as an async function.
    
    Usage:
        @async_wrapper
        def blocking_function(arg1, arg2):
            # This is a blocking function
            time.sleep(5)
            return result
        
        # Can now be called as:
        result = await blocking_function(arg1, arg2)
    """
    @wraps(sync_func)
    async def wrapper(*args, **kwargs):
        return await run_sync(sync_func, *args, **kwargs)
    return wrapper

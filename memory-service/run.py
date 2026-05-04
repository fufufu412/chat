#!/usr/bin/env python3
"""
Application entry point.

Runs the FastAPI app via uvicorn with colorized logging.
uvicorn's own access log is disabled because our ColoredAccessLogMiddleware
already emits a richer, color-coded access line for every request.
"""
import uvicorn


# Minimal uvicorn log-config that disables uvicorn's plain-text access logger
# while keeping error/startup messages flowing through our ColorFormatter.
_LOG_CONFIG = {
    "version": 1,
    "disable_existing_loggers": False,
    "handlers": {},
    "loggers": {
        # Prevent uvicorn from re-adding its own handlers
        "uvicorn":        {"handlers": [], "propagate": True},
        "uvicorn.error":  {"handlers": [], "propagate": True},
        # Silence uvicorn's built-in access log (ours is better)
        "uvicorn.access": {"handlers": [], "propagate": False},
    },
}


if __name__ == "__main__":
    uvicorn.run(
        "main:app",
        host="0.0.0.0",
        port=8080,
        reload=True,
        # Let uvicorn know we handle logging ourselves
        log_config=_LOG_CONFIG,
    )
from setuptools import setup, find_packages

setup(
    name="memory-cli",
    version="1.0.0",
    description="Memory Service CLI - Command-line tool for memory management",
    author="Memory Service Team",
    packages=find_packages(),
    python_requires=">=3.10",
    install_requires=[
        "click>=8.0",
        "requests>=2.28",
    ],
    entry_points={
        'console_scripts': [
            # Local mode CLI (direct database access, no HTTP required)
            'memory=cli.memory_cli:cli',
        ],
    },
    classifiers=[
        "Development Status :: 4 - Beta",
        "Intended Audience :: Developers",
        "Programming Language :: Python :: 3",
        "Programming Language :: Python :: 3.10",
        "Programming Language :: Python :: 3.11",
        "Programming Language :: Python :: 3.12",
    ],
)

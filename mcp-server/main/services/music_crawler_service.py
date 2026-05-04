"""
Music Crawler Service - 歌曲爬取服务
封装 web_server.py 中的 MusicCrawler 类
"""
import sys
import os

# Add src directory to path to import MusicCrawler
sys.path.insert(0, os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), '..', 'src'))

from song.web_server import MusicCrawler


class MusicCrawlerService:
    """歌曲爬取服务"""

    def __init__(self):
        self.crawler = MusicCrawler()

    def search_songs(self, music_name: str) -> dict:
        """
        搜索歌曲并获取完整信息

        Args:
            music_name: 歌曲名称

        Returns:
            dict: 包含搜索结果的字典
        """
        try:
            result = self.crawler.search_and_get_info(music_name)
            if result:
                return {
                    "success": True,
                    "data": result
                }
            else:
                return {
                    "success": False,
                    "error": "未找到该歌曲"
                }
        except Exception as e:
            return {
                "success": False,
                "error": str(e)
            }


# Singleton instance
_music_crawler_service = None


def get_music_crawler_service() -> MusicCrawlerService:
    """获取音乐爬虫服务单例"""
    global _music_crawler_service
    if _music_crawler_service is None:
        _music_crawler_service = MusicCrawlerService()
    return _music_crawler_service
"""
音乐爬虫 - 从 gequbao.com 爬取歌曲下载链接
"""
import re
import os
import requests
import urllib3
from bs4 import BeautifulSoup
from selenium import webdriver
from selenium.webdriver.common.by import By
from selenium.webdriver.chrome.service import Service
from selenium.webdriver.chrome.options import Options
from selenium.webdriver.support.ui import WebDriverWait
from selenium.webdriver.support import expected_conditions as EC
from requests.adapters import HTTPAdapter
from urllib3.util.retry import Retry
from webdriver_manager.chrome import ChromeDriverManager
from typing import Optional, Tuple, Dict


def parse_lrc(lrc_path: str) -> Tuple[list, list]:
    """
    解析LRC歌词文件

    Args:
        lrc_path: LRC文件路径

    Returns:
        (时间列表, 歌词列表)
    """
    times = []
    lyrics = []

    try:
        with open(lrc_path, 'r', encoding='utf-8') as f:
            lines = f.readlines()

        filtered_lines = [line for line in lines if line.strip().startswith('[')]

        for line in filtered_lines:
            match = re.match(r'\[(\d+):(\d+\.?\d*)](.*)', line)
            if match:
                minutes = int(match.group(1))
                seconds = float(match.group(2))
                text = match.group(3).strip()
                time_seconds = minutes * 60 + seconds
                times.append(time_seconds)
                lyrics.append(text)

    except Exception as e:
        print(f"解析LRC失败: {e}")

    return times, lyrics


def format_lrc(lrc_path: str) -> Optional[str]:
    """
    格式化LRC文件，清理并重命名

    Args:
        lrc_path: LRC文件路径

    Returns:
        格式化后的文件路径
    """
    try:
        with open(lrc_path, 'r', encoding='utf-8') as f:
            lines = f.readlines()

        filtered_lines = [line for line in lines if line.strip().startswith('[')]

        for i, line in enumerate(filtered_lines):
            if ']' in line:
                content_afterBracket = line.split(']', 1)[1].strip()
                if not content_afterBracket:
                    filtered_lines[i] = None

        filtered_lines = [line for line in filtered_lines if line is not None]

        with open(lrc_path, 'w', encoding='utf-8') as f:
            f.writelines(filtered_lines)

        with open(lrc_path, 'r', encoding='utf-8') as f:
            content = f.read()

        content = content.replace(' ', '')
        with open(lrc_path, 'w', encoding='utf-8') as f:
            f.write(content)

        first_line_match = re.match(r'\[(\d+):(\d+\.?\d*)](.*)', filtered_lines[0] if filtered_lines else '')
        if first_line_match:
            format_name = first_line_match.group(3).replace('/', ' ').replace('.', ' ').strip()
            lyrics_dir = os.path.dirname(lrc_path)
            new_path = os.path.join(lyrics_dir, f"{format_name}.lrc")
            os.rename(lrc_path, new_path)
            return new_path

        return lrc_path
    except Exception as e:
        print(f"格式化LRC失败: {e}")
        return None


def get_download_link_selenium(url: str) -> Optional[Dict[str, str]]:
    """
    使用Selenium获取播放页面中的下载链接和专辑图片

    Args:
        url: 歌曲页面URL

    Returns:
        包含下载链接、图片URL、时长的字典
    """
    options = Options()
    options.add_argument('--headless')
    options.add_argument('--disable-gpu')
    options.add_argument('--no-sandbox')
    options.add_argument('--disable-dev-shm-usage')
    options.add_argument('--disable-blink-features=AutomationControlled')
    options.add_experimental_option('excludeSwitches', ['enable-automation'])
    options.add_experimental_option('useAutomationExtension', False)

    driver = None
    result = {
        'download_url': None,
        'image_url': None,
        'duration': None
    }

    try:
        service = Service(ChromeDriverManager().install())
        driver = webdriver.Chrome(service=service, options=options)
        driver.get(url)

        wait = WebDriverWait(driver, 15)

        pic_element = wait.until(EC.presence_of_element_located((By.CSS_SELECTOR, "div.aplayer-pic")))
        pic_style = pic_element.get_attribute('style')

        pic_match = re.search(r'url\([\'"]?([^\'")]+)[\'"]?\)', pic_style)
        if pic_match:
            result['image_url'] = pic_match.group(1)

        time_element = wait.until(EC.presence_of_element_located((By.CSS_SELECTOR, "span.aplayer-dtime")))
        result['duration'] = time_element.get_attribute('innerText')

        download_element = wait.until(EC.presence_of_element_located((By.CSS_SELECTOR, "a#btn-download-mp3")))
        result['download_url'] = download_element.get_attribute('href')

    except Exception as e:
        print(f"Selenium获取信息失败: {e}")
    finally:
        if driver:
            driver.quit()

    return result


class MusicCrawler:
    """歌曲爬取类"""

    BASE_URL = "http://www.gequbao.com"

    def __init__(self):
        self.session = requests.Session()
        self.session.headers.update({
            'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36',
            'Accept': 'text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8',
            'Accept-Language': 'zh-CN,zh;q=0.9,en;q=0.8',
        })
        self.session.verify = False
        urllib3.disable_warnings()
        retry = Retry(total=3, backoff_factor=1, status_forcelist=[500, 502, 503, 504])
        adapter = HTTPAdapter(max_retries=retry)
        self.session.mount('https://', adapter)

        # 启动一次 Chrome，整个爬虫生命周期复用
        self._driver = self._create_driver()

    def _create_driver(self):
        """创建并返回 headless Chrome 实例"""
        options = Options()
        options.add_argument('--headless')
        options.add_argument('--disable-gpu')
        options.add_argument('--no-sandbox')
        options.add_argument('--disable-dev-shm-usage')
        options.add_argument('--disable-blink-features=AutomationControlled')
        options.add_experimental_option('excludeSwitches', ['enable-automation'])
        options.add_experimental_option('useAutomationExtension', False)
        driver_path = os.path.join(os.path.dirname(os.path.dirname(__file__)), 'main', 'driver', 'chromedriver-win64', 'chromedriver.exe')
        service = Service(driver_path)
        return webdriver.Chrome(service=service, options=options)

    def close(self):
        """关闭 Chrome，释放资源"""
        if self._driver:
            self._driver.quit()
            self._driver = None

    def __del__(self):
        self.close()


    def search_music(self, music_name: str) -> Optional[str]:
        """
        使用复用的 Chrome 实例搜索歌曲，返回歌曲页面URL

        Args:
            music_name: 歌曲名称

        Returns:
            歌曲页面URL，失败返回None
        """
        from urllib.parse import quote
        try:
            search_url = f"{self.BASE_URL}/s/{quote(music_name)}"
            self._driver.get(search_url)

            wait = WebDriverWait(self._driver, 15)
            link_element = wait.until(
                EC.presence_of_element_located((By.CSS_SELECTOR, "a[href*='/music/']"))
            )
            href = link_element.get_attribute('href')
            if href:
                return href if href.startswith('http') else f"{self.BASE_URL}{href}"
            return None
        except Exception as e:
            print(f"搜索失败: {e}")
            return None


    def get_lyrics(self, music_name: str) -> Optional[str]:
        """
        获取歌词内容并保存到文件

        Args:
            music_name: 歌曲名称

        Returns:
            保存的歌词文件路径
        """
        try:
            music_url = self.search_music(music_name)
            if not music_url:
                return None

            response = self.session.get(music_url, timeout=10)
            response.raise_for_status()

            soup = BeautifulSoup(response.text, 'html.parser')
            divs = soup.find_all('div')

            lyrics_dir = r"C:\Users\86152\Desktop\歌词"
            os.makedirs(lyrics_dir, exist_ok=True)
            file_path = os.path.join(lyrics_dir, f"{music_name}.lrc")

            for div in divs:
                text = div.get_text().strip()
                if text:
                    with open(file_path, 'w', encoding='utf-8') as f:
                        f.write(text)
                    break

            return file_path
        except Exception as e:
            print(f"获取歌词失败: {e}")
            return None

    def download_image(self, image_url: str, save_path: str) -> bool:
        """
        下载专辑图片

        Args:
            image_url: 图片URL
            save_path: 保存路径

        Returns:
            是否成功
        """
        try:
            response = self.session.get(image_url, timeout=10)
            response.raise_for_status()

            os.makedirs(os.path.dirname(save_path), exist_ok=True)
            with open(save_path, 'wb') as f:
                f.write(response.content)
            return True
        except Exception as e:
            print(f"下载图片失败: {e}")
            return False

    def search_and_get_info(self, music_name: str) -> Optional[Dict[str, str]]:
        """
        搜索歌曲，仅返回歌曲页面URL

        Args:
            music_name: 歌曲名称

        Returns:
            包含歌曲名称和页面URL的字典
        """
        music_url = self.search_music(music_name)
        if not music_url:
            return None

        return {
            'name': music_name,
            'music_url': music_url,
        }


def main():
    crawler = MusicCrawler()
    try:
        music_name = input("请输入歌曲名称: ").strip()

        if not music_name:
            print("歌曲名称不能为空")
            return

        print(f"正在搜索: {music_name}")
        result = crawler.search_and_get_info(music_name)

        if result:
            print("\n=== 搜索结果 ===")
            print(f"歌曲名称: {result.get('name', '未知')}")
            print(f"歌曲页面: {result.get('music_url', '未找到')}")
        else:
            print("未找到该歌曲")
    finally:
        crawler.close()


if __name__ == "__main__":
    main()

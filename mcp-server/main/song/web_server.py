"""
Flask Web服务 - 音乐爬虫API
"""
import re
import os
import requests
import urllib3
from bs4 import BeautifulSoup
from urllib.parse import quote
from selenium import webdriver
from selenium.webdriver.common.by import By
from selenium.webdriver.chrome.service import Service
from selenium.webdriver.chrome.options import Options
from selenium.webdriver.support.ui import WebDriverWait
from selenium.webdriver.support import expected_conditions as EC
from webdriver_manager.chrome import ChromeDriverManager
from requests.adapters import HTTPAdapter
from urllib3.util.retry import Retry
from flask import Flask, request, jsonify, render_template_string
from typing import Optional, Dict, Tuple


app = Flask(__name__)


def format_lrc(lrc_path: str) -> Optional[str]:
    """格式化LRC文件"""
    try:
        with open(lrc_path, 'r', encoding='utf-8') as f:
            lines = f.readlines()

        filtered_lines = [line for line in lines if line.strip().startswith('[')]
        for i, line in enumerate(filtered_lines):
            if ']' in line:
                content = line.split(']', 1)[1].strip()
                if not content:
                    filtered_lines[i] = None
        filtered_lines = [l for l in filtered_lines if l is not None]

        with open(lrc_path, 'w', encoding='utf-8') as f:
            f.writelines(filtered_lines)

        with open(lrc_path, 'r', encoding='utf-8') as f:
            content = f.read().replace(' ', '')

        with open(lrc_path, 'w', encoding='utf-8') as f:
            f.write(content)

        first_line = filtered_lines[0] if filtered_lines else ''
        match = re.match(r'\[(\d+):(\d+\.?\d*)](.*)', first_line)
        if match:
            format_name = match.group(3).replace('/', ' ').replace('.', ' ').strip()
            new_path = os.path.join(os.path.dirname(lrc_path), f"{format_name}.lrc")
            os.rename(lrc_path, new_path)
            return new_path
        return lrc_path
    except Exception as e:
        print(f"格式化LRC失败: {e}")
        return None


def parse_lrc(lrc_path: str) -> Tuple[list, list]:
    """解析LRC歌词文件"""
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
                times.append(minutes * 60 + seconds)
                lyrics.append(text)
    except Exception as e:
        print(f"解析LRC失败: {e}")
    return times, lyrics


class MusicCrawler:
    """歌曲爬取类"""

    BASE_URL = "https://www.gequbao.com"

    def __init__(self):
        # requests session（用于歌词等可直接访问的接口）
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

        # 启动一次 Chrome，整个生命周期复用
        self._driver = self._create_driver()

    def _create_driver(self):
        """创建 headless Chrome 实例"""
        options = Options()
        options.add_argument('--headless')
        options.add_argument('--disable-gpu')
        options.add_argument('--no-sandbox')
        options.add_argument('--disable-dev-shm-usage')
        options.add_argument('--disable-blink-features=AutomationControlled')
        options.add_experimental_option('excludeSwitches', ['enable-automation'])
        options.add_experimental_option('useAutomationExtension', False)
        driver_path = os.path.join(os.path.dirname(os.path.dirname(__file__)), 'driver', 'chromedriver-win64', 'chromedriver.exe')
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
        """使用 Selenium 搜索歌曲（绕过TLS指纹），返回歌曲页面URL"""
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

    def get_download_info(self, music_url: str) -> Dict[str, Optional[str]]:
        """使用复用的 Chrome 获取下载链接、专辑图片和时长"""
        result = {'download_url': None, 'image_url': None, 'duration': None}
        try:
            self._driver.get(music_url)
            wait = WebDriverWait(self._driver, 15)

            pic_element = wait.until(EC.presence_of_element_located((By.CSS_SELECTOR, "div.aplayer-pic")))
            pic_style = pic_element.get_attribute('style')
            pic_match = re.search(r"url\(['\"]?([^'\"()]+)['\"]?\)", pic_style)
            if pic_match:
                result['image_url'] = pic_match.group(1)

            time_element = wait.until(EC.presence_of_element_located((By.CSS_SELECTOR, "span.aplayer-dtime")))
            result['duration'] = time_element.get_attribute('innerText')

            download_element = wait.until(EC.presence_of_element_located((By.CSS_SELECTOR, "a#btn-download-mp3")))
            result['download_url'] = download_element.get_attribute('href')
        except Exception as e:
            print(f"获取下载信息失败: {e}")
        return result

    def get_lyrics(self, music_url: str, music_name: str) -> Optional[str]:
        """获取歌词并保存（直接传入 music_url，无需重复搜索）"""
        try:
            response = self.session.get(music_url, timeout=15)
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

    def search_and_get_info(self, music_name: str) -> Optional[Dict]:
        """搜索歌曲并获取完整信息（搜索仅执行一次）"""
        music_url = self.search_music(music_name)
        if not music_url:
            return None

        result = {
            'name': music_name,
            'music_url': music_url,
            'download_url': None,
            'image_url': None,
            'duration': None,
            'lrc_path': None,
        }

        download_info = self.get_download_info(music_url)
        result.update(download_info)

        lrc_path = self.get_lyrics(music_url, music_name)
        if lrc_path:
            result['lrc_path'] = format_lrc(lrc_path)

        return result


crawler = MusicCrawler()

HTML_TEMPLATE = '''
<!DOCTYPE html>
<html>
<head>
    <meta charset="utf-8">
    <title>音乐爬虫</title>
    <style>
        body { font-family: Arial, sans-serif; max-width: 600px; margin: 50px auto; padding: 20px; }
        h1 { text-align: center; color: #333; }
        .search-box { display: flex; gap: 10px; margin-bottom: 20px; }
        input[type="text"] { flex: 1; padding: 10px; font-size: 16px; border: 1px solid #ddd; border-radius: 4px; }
        button { padding: 10px 20px; font-size: 16px; background: #4CAF50; color: white; border: none; border-radius: 4px; cursor: pointer; }
        button:hover { background: #45a049; }
        .result { background: #f9f9f9; padding: 20px; border-radius: 4px; margin-top: 20px; }
        .result p { margin: 10px 0; }
        .result a { color: #4CAF50; }
        .loading { text-align: center; color: #666; }
        .error { color: #f44336; }
    </style>
</head>
<body>
    <h1>🎵 音乐爬虫</h1>
    <div class="search-box">
        <input type="text" id="musicName" placeholder="输入歌曲名称..." value="{{ music_name if music_name else \'\' }}">
        <button onclick="search()">搜索</button>
    </div>
    <div id="result"></div>

    <script>
        function search() {
            const name = document.getElementById(\'musicName\').value.trim();
            if (!name) return;

            document.getElementById(\'result\').innerHTML = \'<p class="loading">正在搜索...</p>\';

            fetch(\'/api/search?name=\' + encodeURIComponent(name))
                .then(r => r.json())
                .then(data => {
                    if (data.error) {
                        document.getElementById(\'result\').innerHTML = \'<p class="error">\'  + data.error + \'</p>\';
                    } else {
                        let html = \'<div class="result">\';
                        html += \'<p><strong>歌曲:</strong> \' + data.name + \'</p>\';
                        html += \'<p><strong>时长:</strong> \' + (data.duration || \'未知\') + \'</p>\';
                        if (data.download_url) {
                            html += \'<p><strong>下载链接:</strong> <a href="\' + data.download_url + \'" target="_blank">点击下载</a></p>\';
                        } else {
                            html += \'<p><strong>下载链接:</strong> 未找到</p>\';
                        }
                        if (data.image_url) {
                            html += \'<p><strong>专辑图片:</strong> <img src="\' + data.image_url + \'" height="100"></p>\';
                        }
                        if (data.lrc_path) {
                            html += \'<p><strong>歌词文件:</strong> \' + data.lrc_path + \'</p>\';
                        }
                        html += \'</div>\';
                        document.getElementById(\'result\').innerHTML = html;
                    }
                })
                .catch(err => {
                    document.getElementById(\'result\').innerHTML = \'<p class="error">请求失败: \' + err + \'</p>\';
                });
        }

        document.getElementById(\'musicName\').addEventListener(\'keypress\', function(e) {
            if (e.key === \'Enter\') search();
        });

        {% if music_name %}
        search();
        {% endif %}
    </script>
</body>
</html>
'''


@app.route('/')
def index():
    return render_template_string(HTML_TEMPLATE)


@app.route('/api/search')
def api_search():
    name = request.args.get('name', '').strip()
    if not name:
        return jsonify({'error': '请输入歌曲名称'})

    result = crawler.search_and_get_info(name)
    if result:
        return jsonify(result)
    else:
        return jsonify({'error': '未找到该歌曲'})


if __name__ == '__main__':
    print("=" * 50)
    print("🎵 音乐爬虫 Web 服务")
    print("=" * 50)
    print("服务地址: http://127.0.0.1:6000")
    print("按 Ctrl+C 停止服务")
    print("=" * 50)
    app.run(host='0.0.0.0', port=6000, debug=False)

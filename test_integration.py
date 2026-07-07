from playwright.sync_api import sync_playwright

url = 'file:///' + 'D:/APP/chat/integration_test.html'.replace('\\', '/')

with sync_playwright() as p:
    browser = p.chromium.launch(headless=True)
    page = browser.new_page()
    console_logs = []
    page.on('console', lambda msg: console_logs.append(f'[{msg.type}] {msg.text}'))

    page.goto(url)
    page.wait_for_load_state('networkidle')
    page.wait_for_timeout(200)

    print('=== Before LLM call ===')
    print('status:', page.locator('#status').inner_text())
    print('grid items:', page.locator('#grid > div').count())
    print('log:', page.locator('#log').inner_text())
    print()

    # 模拟 LLM 调用 executeScript（host 端侧信道推送 tool-result）
    page.evaluate('window.simulateLLMCall()')
    page.wait_for_timeout(500)

    print('=== After LLM call (host push) ===')
    print('status:', page.locator('#status').inner_text())
    print('grid items:', page.locator('#grid > div').count())
    print('log:')
    print(page.locator('#log').inner_text())
    print()
    print('--- HTML rendered ---')
    print(page.locator('#grid').inner_html()[:400])

    browser.close()

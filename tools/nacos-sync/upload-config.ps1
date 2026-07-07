# PowerShell 脚本：把 dist/nacos-config/ 下的拆分文件上传到 Nacos
#
# 用法（PowerShell）：
#   cd D:\APP\chat
#   .\tools\nacos-sync\upload-config.ps1
#
# 可选环境变量：
#   $env:NACOS_SERVER  默认 39.106.125.131:8848

$ErrorActionPreference = "Stop"

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$ProjectRoot = (Split-Path -Parent $ScriptDir) | Split-Path -Parent
$DistDir = Join-Path $ProjectRoot "dist/nacos-config"
$Server = if ($env:NACOS_SERVER) { $env:NACOS_SERVER } else { "39.106.125.131:8848" }
$Group = "DEFAULT_GROUP"
# Nacos "public" namespace 的实际 ID 是空字符串，不是字面量 "public"。
# 如果传 tenant=public，Nacos 会返回 200/true 但不存数据（沉默失败）。
$Tenant = ""

# ============ 查找 Python ============
$Python = $null
$candidates = @("py", "python", "python3")
foreach ($cmd in $candidates) {
    $found = Get-Command $cmd -ErrorAction SilentlyContinue
    if ($found) { $Python = $found.Source; break }
}
if (-not $Python) {
    # 常见安装路径兜底（用 / 分隔避免 PowerShell 转义问题）
    $localApp = $env:LOCALAPPDATA -replace '\\', '/'
    $userProfile = $env:USERPROFILE -replace '\\', '/'
    $fallbackPaths = @(
        "${localApp}/Programs/Python/Python311/python.exe",
        "${localApp}/Programs/Python/Python312/python.exe",
        "${localApp}/Programs/Python/Python310/python.exe",
        "C:/Python311/python.exe",
        "C:/Python312/python.exe",
        "${userProfile}/AppData/Roaming/python/python.exe"
    )
    foreach ($p in $fallbackPaths) {
        if (Test-Path $p) { $Python = $p; break }
    }
}
if (-not $Python) {
    Write-Host "ERROR: 找不到 Python" -ForegroundColor Red
    Write-Host "       请安装 Python 3 并把 python.exe 加到 PATH，或用以下命令找到后回填" -ForegroundColor Red
    Write-Host "       \$env:NACOS_PYTHON = 'C:\path\to\python.exe'" -ForegroundColor Red
    exit 1
}
Write-Host "==> 使用 Python: $Python" -ForegroundColor Cyan

# ============ 1. 打包 ============
Write-Host "==> 1) 打包 assets -> $DistDir" -ForegroundColor Cyan
& $Python (Join-Path $ScriptDir "pack.py")

# ============ 2. 上传 ============
Write-Host ""
Write-Host "==> 2) 上传至 Nacos: $Server (namespace=$Tenant, group=$Group)" -ForegroundColor Cyan

if (-not (Test-Path $DistDir)) {
    Write-Host "ERROR: 目录不存在: $DistDir" -ForegroundColor Red
    exit 1
}
$files = Get-ChildItem -Path $DistDir -Filter "chat-*.json" | Sort-Object Name
if ($files.Count -eq 0) {
    Write-Host "ERROR: $DistDir 下没有找到 chat-*.json 文件" -ForegroundColor Red
    exit 1
}

$okCount = 0
$failCount = 0
foreach ($file in $files) {
    $dataId = $file.BaseName
    $content = Get-Content $file.FullName -Raw -Encoding UTF8
    $uri = "http://$Server/nacos/v1/cs/configs"

    $body = @{
        dataId  = $dataId
        group   = $Group
        tenant  = $Tenant
        content = $content
    }

    try {
        $resp = Invoke-WebRequest -Uri $uri -Method Post -Body $body -ContentType "application/x-www-form-urlencoded" -UseBasicParsing -TimeoutSec 10
        if ($resp.StatusCode -eq 200) {
            Write-Host "  OK   $dataId" -ForegroundColor Green
            $okCount++
        } else {
            Write-Host "  FAIL $dataId (HTTP $($resp.StatusCode))" -ForegroundColor Red
            $failCount++
        }
    } catch {
        Write-Host "  FAIL $dataId ($($_.Exception.Message))" -ForegroundColor Red
        $failCount++
    }
}

Write-Host ""
Write-Host "==> 上传完成: $okCount 成功, $failCount 失败 (共 $($files.Count) 个)" -ForegroundColor $(if ($failCount -eq 0) { "Green" } else { "Yellow" })

if ($failCount -gt 0) { exit 1 }

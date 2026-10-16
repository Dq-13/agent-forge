# ============================================================
#  start_redis.ps1 —— 启动本地 Redis（agent-forge 开发用）
#
#  用法（在 IDEA 底部的 Terminal 里执行）：
#      powershell -ExecutionPolicy Bypass -File "C:\Users\WDQ\IdeaProjects\smart-library\docs\setup\start_redis.ps1"
#
#  ⚠️ 为什么需要一个脚本，而不是直接写一条命令：
#     Redis 8.x 的 Windows(MSYS2) 版【不认 Windows 绝对路径】。
#     下面这样写会失败：
#         redis-server.exe E:\Redis\...\redis.conf
#     报错：
#         Fatal error, can't open config file
#         '/cygdrive/c/.../E:\Redis\...\redis.conf': No such file or directory
#     因为 MSYS2 会把 "E:\Redis\...\redis.conf" 当成【相对路径】，
#     拼接到当前工作目录后面，所以永远找不到文件。
#
#     正确做法：先切到 Redis 目录，配置文件用相对名 redis.conf。
#     本脚本就是替你做了这件事。
#
#  ⚠️ 这个窗口不能关！Redis 是前台进程，关掉终端 = Redis 停止。
#     需要执行别的命令时，在 IDEA Terminal 面板点 "+" 新开一个标签。
# ============================================================

$ErrorActionPreference = 'Stop'

# ---------- 配置区（Redis 换目录了就改这里） ----------
$RedisDir = 'E:\Redis\Redis-8.10.2-Windows-x64-msys2'
$ConfFile = 'redis.conf'
$RedisCli = 'redis-cli.exe'
# ------------------------------------------------------

if (-not (Test-Path $RedisDir)) {
    Write-Host ""
    Write-Host ("  [中止] Redis 目录不存在：" + $RedisDir) -ForegroundColor Red
    Write-Host "        请修改本脚本顶部的 `$RedisDir" -ForegroundColor Red
    Write-Host ""
    exit 1
}

$exe = Join-Path $RedisDir 'redis-server.exe'
if (-not (Test-Path $exe)) {
    Write-Host ""
    Write-Host ("  [中止] 找不到 redis-server.exe：" + $exe) -ForegroundColor Red
    Write-Host ""
    exit 1
}

$confPath = Join-Path $RedisDir $ConfFile
if (-not (Test-Path $confPath)) {
    Write-Host ""
    Write-Host ("  [中止] 找不到配置文件：" + $confPath) -ForegroundColor Red
    Write-Host ""
    exit 1
}

# 如果 6379 已经在监听，说明 Redis 已经跑起来了，不用重复启动
$listening = Get-NetTCPConnection -LocalPort 6379 -State Listen -ErrorAction SilentlyContinue
if ($listening) {
    Write-Host ""
    Write-Host "  Redis 似乎已经在运行（6379 端口已被监听）。" -ForegroundColor Yellow
    Write-Host "  正在用 redis-cli 确认 ..." -ForegroundColor Yellow
    $cli = Join-Path $RedisDir $RedisCli
    if (Test-Path $cli) {
        $pong = & $cli ping 2>&1
        Write-Host ("  redis-cli ping → " + ($pong | Out-String).Trim()) -ForegroundColor Green
    }
    Write-Host ""
    Write-Host "  如果确实已经跑起来了，直接关掉本窗口即可，不需要再启动一次。" -ForegroundColor Cyan
    Write-Host "  本脚本将在 5 秒后退出。"
    Start-Sleep -Seconds 5
    exit 0
}

Write-Host ""
Write-Host "=========================================================" -ForegroundColor Cyan
Write-Host "  启动 Redis" -ForegroundColor Cyan
Write-Host "=========================================================" -ForegroundColor Cyan
Write-Host ("  目录   : " + $RedisDir)
Write-Host ("  配置   : " + $ConfFile)
Write-Host ("  端口   : 6379")
Write-Host ""
Write-Host "  ⚠️ 本窗口不能关闭，关了 Redis 就停了。" -ForegroundColor Yellow
Write-Host "     要执行别的命令，请在 IDEA Terminal 面板点 + 新开标签。"
Write-Host ""
Write-Host "  期待看到最后一行：【Ready to accept connections tcp】" -ForegroundColor Green
Write-Host "=========================================================" -ForegroundColor Cyan
Write-Host ""

# 关键：必须先 cd 到 Redis 目录，配置文件用相对名
Set-Location $RedisDir
& '.\redis-server.exe' $ConfFile

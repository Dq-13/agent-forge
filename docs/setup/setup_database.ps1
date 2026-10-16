# ============================================================
#  agent-forge 数据库初始化脚本
# ------------------------------------------------------------
#  作用：一条命令完成 agentforge 库的建库、建表、建账号、授权
#
#  用法（在 IDEA 底部 Terminal 里执行）：
#      powershell -ExecutionPolicy Bypass -File <本文件路径>
#
#  为什么用脚本而不是在 IDEA 控制台里粘 SQL：
#      IDEA 控制台默认只执行「光标所在的那一条语句」，
#      一个 7 条语句的建库脚本很容易只跑了 1 条，而且漏跑不报错。
#      本脚本用 mysql 的输入重定向，保证整个 .sql 文件一次跑完。
#
#  可重复执行：脚本用了 CREATE DATABASE IF NOT EXISTS / CREATE USER IF NOT EXISTS，
#      但注意 DROP TABLE IF EXISTS user 会清空 user 表 —— 第 1 步阶段无数据，无所谓。
# ============================================================

$ErrorActionPreference = 'Stop'

# ---------- 配置区（想改就改这里） ----------
$DbName   = 'agentforge'          # 数据库名
$AppUser  = 'agentforge_app'      # 应用连接用的账号（最小权限）
$DbHost   = 'localhost'
$DbPort   = 3306
# -------------------------------------------

$here = $PSScriptRoot
if ([string]::IsNullOrWhiteSpace($here)) { $here = Split-Path -Parent $MyInvocation.MyCommand.Path }
if ([string]::IsNullOrWhiteSpace($here)) { $here = (Get-Location).Path }

$sqlFile = Join-Path $here 'init_agentforge.sql'
$pwFile  = Join-Path $here 'app_password.txt'

function Step($n, $total, $text) {
    Write-Host ""
    Write-Host ("  [" + $n + "/" + $total + "] " + $text) -ForegroundColor Yellow
}
function Ok($text)   { Write-Host ("        [OK] " + $text) -ForegroundColor Green }
function Bad($text)  { Write-Host ("        [XX] " + $text) -ForegroundColor Red }
function Die($text)  {
    Write-Host ""
    Write-Host ("  [中止] " + $text) -ForegroundColor Red
    Write-Host ""
    exit 1
}

Write-Host ""
Write-Host "=========================================================" -ForegroundColor Cyan
Write-Host "  agent-forge 数据库初始化" -ForegroundColor Cyan
Write-Host "=========================================================" -ForegroundColor Cyan

# ---------- 前置检查 ----------
if (-not (Test-Path $sqlFile)) { Die ("找不到建表脚本：" + $sqlFile) }
if (-not (Get-Command mysql -ErrorAction SilentlyContinue)) {
    Die "PATH 里找不到 mysql 命令。请确认 C:\Program Files\MySQL\MySQL Server 8.0\bin 已加入 PATH。"
}

# ---------- 1. 取得 root 密码 ----------
Step 1 5 "取得 root 密码"
# 优先读环境变量 MYSQL_ROOT_PASSWORD（无人值守运行 / 自动化测试用），否则交互输入
if (-not [string]::IsNullOrWhiteSpace($env:MYSQL_ROOT_PASSWORD)) {
    $rootPwd = $env:MYSQL_ROOT_PASSWORD
    Ok "使用环境变量 MYSQL_ROOT_PASSWORD"
} else {
    $sec  = Read-Host "        请输入 MySQL root 密码" -AsSecureString
    $bstr = [System.Runtime.InteropServices.Marshal]::SecureStringToBSTR($sec)
    $rootPwd = [System.Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr)
    [System.Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr)
}
if ([string]::IsNullOrWhiteSpace($rootPwd)) { Die "root 密码为空" }

# 用环境变量传密码，避免出现在命令行参数里（命令行参数在进程列表中可见）
$env:MYSQL_PWD = $rootPwd

# ---------- 2. 验证连接（把「连不上」和「SQL 写错」分开） ----------
Step 2 5 "验证 MySQL 连接"
$probe = & mysql --host=$DbHost --port=$DbPort --user=root --skip-column-names --batch `
                 --execute="SELECT CONCAT(@@version,'|',@@port,'|',@@datadir);" 2>&1
if ($LASTEXITCODE -ne 0) {
    Write-Host ($probe | Out-String) -ForegroundColor Red
    Die "root 连接失败。请检查密码，并确认 MySQL80 服务正在运行。"
}
$p = ($probe | Out-String).Trim().Split('|')
Ok ("MySQL 版本 : " + $p[0])
Ok ("端口       : " + $p[1])
Ok ("数据目录   : " + $p[2])

if ([version]$p[0] -lt [version]'8.0.16') {
    Write-Host ("        [注意] MySQL " + $p[0] + " 低于 8.0.16，CHECK 约束会被静默忽略") -ForegroundColor Yellow
}

# ---------- 3. 设置应用账号密码 ----------
Step 3 5 "设置应用账号密码"

if (Test-Path $pwFile) {
    $appPwd = (Get-Content $pwFile -Raw).Trim()
    Ok "复用已有密码（来自 app_password.txt）"
} elseif (-not [string]::IsNullOrWhiteSpace($env:AGENTFORGE_APP_PASSWORD)) {
    $appPwd = $env:AGENTFORGE_APP_PASSWORD
    [System.IO.File]::WriteAllText($pwFile, $appPwd, (New-Object System.Text.UTF8Encoding($false)))
    Ok "使用环境变量 AGENTFORGE_APP_PASSWORD，并已保存到 app_password.txt"
} else {
    Write-Host "        为应用账号 $AppUser 设置一个密码（不会显示在屏幕上）" -ForegroundColor DarkGray
    $sec2  = Read-Host "        请输入密码" -AsSecureString
    $bstr2 = [System.Runtime.InteropServices.Marshal]::SecureStringToBSTR($sec2)
    $appPwd = [System.Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr2)
    [System.Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr2)
    if ([string]::IsNullOrWhiteSpace($appPwd)) { Die "应用账号密码为空" }
    if ($appPwd.Length -lt 12) { Die "密码太短（至少 12 位）。这是要给应用长期使用的凭据。" }
    # 存成 UTF-8 无 BOM，方便其它脚本读取
    [System.IO.File]::WriteAllText($pwFile, $appPwd, (New-Object System.Text.UTF8Encoding($false)))
    Ok ("已保存到 " + $pwFile)
}
$env:MYSQL_PWD = $rootPwd

# ---------- 4. 生成临时 SQL 并执行 ----------
Step 4 5 "执行建库脚本"

$sql = [System.IO.File]::ReadAllText($sqlFile, [System.Text.Encoding]::UTF8)

foreach ($ph in @('CHANGE_ME_APP_PASSWORD', 'CHANGE_ME_DB_NAME', 'CHANGE_ME_APP_USER')) {
    if ($sql -notmatch [regex]::Escape($ph)) { Die ("init_agentforge.sql 里找不到占位符 " + $ph) }
}

$sql = $sql.Replace('CHANGE_ME_DB_NAME',      $DbName)
$sql = $sql.Replace('CHANGE_ME_APP_USER',     $AppUser)
$sql = $sql.Replace('CHANGE_ME_APP_PASSWORD', $appPwd)

$tmp = Join-Path $env:TEMP ("agentforge_init_" + [guid]::NewGuid().ToString('N').Substring(0,8) + ".sql")
# 必须 UTF-8 无 BOM：mysql 客户端不认 BOM，会把 BOM 当成语法错误
[System.IO.File]::WriteAllText($tmp, $sql, (New-Object System.Text.UTF8Encoding($false)))

# 用 cmd 的 < 重定向，保证整个文件一次执行完
# --default-character-set=utf8mb4 保证中文注释不乱码（Windows 命令行默认是 GBK）
$out  = & cmd /c ("mysql --host=" + $DbHost + " --port=" + $DbPort + " --user=root --default-character-set=utf8mb4 < `"" + $tmp + "`" 2>&1")
$code = $LASTEXITCODE
Remove-Item $tmp -Force -ErrorAction SilentlyContinue

if ($code -ne 0) {
    Write-Host ""
    Write-Host ($out | Out-String) -ForegroundColor Red
    Die ("SQL 执行失败（mysql 退出码 " + $code + "）")
}
Ok "建库脚本执行完成（mysql 无输出 = 所有语句都成功）"

# ---------- 5. 验证 ----------
Step 5 5 "验证结果"
Write-Host ""

$checks = @(
    @{ Name = '数据库存在';        Sql = "SELECT SCHEMA_NAME FROM information_schema.SCHEMATA WHERE SCHEMA_NAME='$DbName';";                                        Want = $DbName }
    @{ Name = '表 user 存在';      Sql = "SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA='$DbName' AND TABLE_NAME='user';";                    Want = 'user' }
    @{ Name = '应用账号存在';      Sql = "SELECT user FROM mysql.user WHERE user='$AppUser';";                                                                     Want = $AppUser }
    @{ Name = '已授予 4 项 DML';   Sql = "SELECT COUNT(*) FROM information_schema.SCHEMA_PRIVILEGES WHERE GRANTEE LIKE '%$AppUser%' AND TABLE_SCHEMA='$DbName';";    Want = '4' }
    @{ Name = 'CHECK 约束生效';    Sql = "SELECT CONSTRAINT_NAME FROM information_schema.TABLE_CONSTRAINTS WHERE TABLE_SCHEMA='$DbName' AND TABLE_NAME='user' AND CONSTRAINT_TYPE='CHECK';"; Want = 'chk_user_role' }
    @{ Name = '唯一索引存在';      Sql = "SELECT INDEX_NAME FROM information_schema.STATISTICS WHERE TABLE_SCHEMA='$DbName' AND TABLE_NAME='user' AND INDEX_NAME='uk_username' LIMIT 1;"; Want = 'uk_username' }
    @{ Name = '角色索引存在';      Sql = "SELECT INDEX_NAME FROM information_schema.STATISTICS WHERE TABLE_SCHEMA='$DbName' AND TABLE_NAME='user' AND INDEX_NAME='idx_role' LIMIT 1;";     Want = 'idx_role' }
    @{ Name = '中文注释不乱码';    Sql = "SELECT COLUMN_COMMENT FROM information_schema.COLUMNS WHERE TABLE_SCHEMA='$DbName' AND TABLE_NAME='user' AND COLUMN_NAME='password';"; Want = 'BCrypt' }
    @{ Name = '审计字段 NOT NULL'; Sql = "SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA='$DbName' AND TABLE_NAME='user' AND COLUMN_NAME IN ('create_time','update_time') AND IS_NULLABLE='NO';"; Want = '2' }
)

$pass = 0
foreach ($c in $checks) {
    # 必须先把 SQL 取到普通变量：
    # 直接写 --execute=$c.Sql 会被 PowerShell 解析成两个参数（--execute=$c 和字面量 .Sql）
    $q   = $c.Sql
    $r   = & mysql --host=$DbHost --port=$DbPort --user=root --default-character-set=utf8mb4 --skip-column-names --batch --execute=$q 2>&1
    $got = ($r | Out-String).Trim()
    if ($got -like ("*" + $c.Want + "*")) { Ok $c.Name; $pass++ }
    else { Bad ($c.Name + "  → 期望包含 '" + $c.Want + "'，实际 '" + $got + "'") }
}

Write-Host ""
Write-Host "=========================================================" -ForegroundColor Cyan
if ($pass -eq $checks.Count) {
    Write-Host ("  全部通过（" + $pass + "/" + $checks.Count + "），数据库初始化完成") -ForegroundColor Green
    Write-Host ""
    Write-Host "  下一步要用到的连接信息：" -ForegroundColor Cyan
    Write-Host ("    库名   : " + $DbName)
    Write-Host ("    账号   : " + $AppUser)
    Write-Host ("    密码   : 见 " + $pwFile)
    Write-Host ""
    Write-Host "  配 application.yaml 环境变量时的写法：" -ForegroundColor Yellow
    Write-Host ("    DB_USERNAME=" + $AppUser)
    Write-Host ("    DB_PASSWORD=" + $appPwd)
} else {
    Write-Host ("  有 " + ($checks.Count - $pass) + " 项未通过，请把上面 [XX] 行发出来") -ForegroundColor Red
}
Write-Host "=========================================================" -ForegroundColor Cyan
Write-Host ""

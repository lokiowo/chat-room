$ErrorActionPreference = 'Stop'
Set-Location (Join-Path $PSScriptRoot '..')
$port = 8080
foreach ($line in Get-Content -LiteralPath config.properties -Encoding UTF8) {
    if ($line -match '^\s*http\.port\s*=\s*(\d+)\s*$') { $port = [int]$Matches[1] }
}
$origin = "http://127.0.0.1:$port"
try {
    $health = Invoke-RestMethod "$origin/health" -TimeoutSec 4
    if ($health.db -ne 'up') { throw 'MySQL 未就绪' }
} catch {
    Write-Host "[实时聊天室] 本地服务或数据库未就绪，请先检查 $origin/health 和 MySQL。"
    exit 1
}

# 只检查指向本项目 HTTP 地址的 cloudflared 进程，通过本机状态接口取当前域名。
$pattern = '(?:^|\s)--url(?:=|\s+)"?http://(?:127\.0\.0\.1|localhost):' + $port + '/?"?(?:\s|$)'
$existing = @(Get-CimInstance Win32_Process -Filter "Name='cloudflared.exe'" |
    Where-Object { $_.CommandLine -match $pattern })
foreach ($proc in $existing) {
    $listeners = Get-CimInstance -Namespace root/StandardCimv2 -ClassName MSFT_NetTCPConnection `
        -Filter "OwningProcess=$($proc.ProcessId) AND State=2 AND LocalAddress='127.0.0.1'"
    foreach ($listener in $listeners) {
        $local = "http://127.0.0.1:$($listener.LocalPort)"
        try {
            $domain = (Invoke-RestMethod "$local/quicktunnel" -TimeoutSec 2).hostname
            $ready = Invoke-RestMethod "$local/ready" -TimeoutSec 2
            if ($domain -match '^[a-z0-9-]+\.trycloudflare\.com$' -and $ready.readyConnections -gt 0) {
                Write-Host "[实时聊天室] 原隧道在线，继续使用 https://$domain"
                Write-Host '可以关闭本次查询窗口，请保留原隧道进程。'
                exit 0
            }
        } catch { continue }
    }
}
if ($existing.Count) {
    Write-Host '[实时聊天室] 已有隧道进程，暂时未读到可用地址。请查看原窗口，稍后再查询。'
    exit 1
}
if (!(Get-Command cloudflared.exe -ErrorAction SilentlyContinue)) {
    Write-Host '[实时聊天室] 找不到 cloudflared.exe，请确认已安装并加入 PATH。'
    exit 1
}
Write-Host "[实时聊天室] 正在为 $origin 建立临时公网地址。请保持此窗口运行。"
& cloudflared.exe tunnel --url $origin --no-autoupdate
if ($LASTEXITCODE -ne 0) {
    Write-Host '[实时聊天室] 隧道已退出。如果提示 429，请稍后再试，避免连续申请。'
    exit 1
}

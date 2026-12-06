$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot
if (!(Test-Path .env) -or (Get-Item .env -Force).Length -eq 0) { throw 'Create .env from .env.example before starting.' }
New-Item -Force -ItemType Directory logs,data,.runtime | Out-Null
$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\java.exe' } else { (Get-Command java.exe).Source }
$version = (Get-Command $java).FileVersionInfo.ProductVersion
if ($version -and $version -notmatch '(^|\s)21([.\s]|$)') {
  Write-Host 'Use Java 21. The application also checks Java compatibility at startup.'
}
$started = @()
function Start-Natsilo($name, $module, $port, $merchant) {
    $jar = Join-Path $module "target\$module.jar"
    if (!(Test-Path $jar)) { $jar = "release\$module.jar" }
    if (!(Test-Path $jar)) { throw "Missing $jar. Run .\mvnw.cmd clean package." }
    $client = New-Object System.Net.Sockets.TcpClient
    try { $client.Connect('127.0.0.1', $port); $inUse = $true }
    catch { $inUse = $false }
    finally { $client.Dispose() }
    if ($inUse) { throw "Port $port is in use. Run .\stop-all.ps1 first." }
    $env:SERVER_PORT = "$port"
    $env:MERCHANT_ID = $merchant
    $env:DB_NAME = $name
    $p = Start-Process -FilePath $java -ArgumentList @('-XX:ActiveProcessorCount=2','-Xmx256m','-jar',$jar) -WorkingDirectory $PSScriptRoot -RedirectStandardOutput "logs\$name.log" -RedirectStandardError "logs\$name.err.log" -WindowStyle Hidden -PassThru
    $script:started += $p
    $p.Id | Set-Content ".runtime\$name.pid"
    for ($i=0; $i -lt 90; $i++) {
        $p.Refresh()
        if ($p.HasExited) { throw "$name failed. Check logs\$name.log and logs\$name.err.log." }
        try {
            $health = Invoke-RestMethod -Uri "http://127.0.0.1:$port/actuator/health" -TimeoutSec 2
            if ($health.status -eq 'UP') { Write-Host "${name} :$port UP"; return }
        } catch {}
        Start-Sleep -Seconds 1
    }
    throw "$name did not become healthy. Check logs\$name.log."
}
try {
    Start-Natsilo 'payment-mock' 'payment-mock' 8091 'A'
    Start-Natsilo 'merchant-a' 'merchant' 8081 'A'
    Start-Natsilo 'merchant-b' 'merchant' 8082 'B'
    Start-Natsilo 'merchant-c' 'merchant' 8083 'C'
    Start-Natsilo 'control' 'control' 8090 'A'
    Start-Natsilo 'buyer' 'buyer' 8080 'A'
    Write-Host 'Open http://localhost:8080'
} catch {
    foreach ($p in $started) { Stop-Process -Id $p.Id -ErrorAction SilentlyContinue }
    throw
}

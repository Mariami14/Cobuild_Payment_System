$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot
foreach ($name in 'buyer','control','merchant-c','merchant-b','merchant-a','payment-mock') {
    $file = ".runtime\$name.pid"
    if (!(Test-Path $file)) { continue }
    $javaPid = (Get-Content $file).Trim()
    if ($javaPid -match '^\d+$') {
        $proc = Get-CimInstance Win32_Process -Filter "ProcessId = $javaPid"
        if ($proc -and $proc.Name -eq 'java.exe' -and $proc.CommandLine -match '-jar (buyer|control|merchant|payment-mock)\\target\\|\-jar release\\(buyer|control|merchant|payment-mock)\.jar') {
            Stop-Process -Id $javaPid
            Wait-Process -Id $javaPid -Timeout 5 -ErrorAction SilentlyContinue
        }
    }
    Remove-Item $file
}

# Tests the download rules against practice networks on this PC. Nothing goes to the internet.
#   test_rules.ps1 [-Arch arm64|x64] [-Python path\python.exe] [-Only download,files]
param([ValidateSet("x64", "arm64")] [string] $Arch = "x64", [string] $Python = "python", [string[]] $Only = @())
$exe = "$PSScriptRoot\build\tests_$Arch\rules.exe"; $logs = "$PSScriptRoot\build\tests_$Arch\log"
Remove-Item $logs -Recurse -Force -ErrorAction SilentlyContinue; New-Item -ItemType Directory -Force $logs | Out-Null
$env:PYTHON = $Python; $env:SWARMS = (Resolve-Path "$PSScriptRoot\..\macos\Tests\swarms").Path; $env:PYTHONDONTWRITEBYTECODE = "1"
$failed = 0
# The speeds are measured without the others
foreach ($group in ("rules", "download", "files", "remove", "queue", "magnet"), ("encryption", "stall", "complete", "recheck"), ("overhead", "mixed")) {
    $names = $group | Where-Object { !$Only -or $_ -in $Only }
    if (!$names) { continue }
    Write-Host "Running side by side: $($names -join ', ')" -ForegroundColor Cyan
    $running = foreach ($n in $names) {
        $p = Start-Process $exe $n -NoNewWindow -PassThru -RedirectStandardOutput "$logs\$n.txt" -RedirectStandardError "$logs\$n.err.txt"
        $null = $p.Handle; [pscustomobject]@{ Name = $n; Process = $p }
    }
    foreach ($r in $running) {
        $r.Process.WaitForExit()
        $text = Get-Content "$logs\$($r.Name).txt" -Encoding UTF8; $good = @($text -match '^    ok ').Count
        if ($r.Process.ExitCode) {
            $failed++; Write-Host ("  {0,-12} FAILED" -f $r.Name) -ForegroundColor Red
            $text | Where-Object { $_ -match 'FAIL ' } | ForEach-Object { Write-Host "    $_" -ForegroundColor Red }
        } else { Write-Host ("  {0,-12} {1} checks passed" -f $r.Name, $good) -ForegroundColor Green }
    }
}
if ($failed) { throw "$failed groups failed" }
Write-Host "ALL GROUPS PASSED" -ForegroundColor Green

# Builds the engine test for x64 and ARM64 and runs it. An ARM PC runs both, a normal PC only x64.
param([ValidateSet("x64", "arm64", "all")] [string] $Arch = "all")
$ErrorActionPreference = "Stop"
$root = $PSScriptRoot; $deps = "$root\deps"; $out = "$root\build\test"
New-Item -ItemType Directory -Force $out | Out-Null
$vs = & "${env:ProgramFiles(x86)}\Microsoft Visual Studio\Installer\vswhere.exe" -latest -property installationPath
$onArm = $env:PROCESSOR_ARCHITECTURE -eq "ARM64"; $failed = 0
foreach ($a in $(if ($Arch -eq "all") { "x64", "arm64" } else { $Arch })) {
    $tools = if ($onArm) { if ($a -eq "arm64") { "arm64" } else { "arm64_amd64" } } else { if ($a -eq "arm64") { "amd64_arm64" } else { "amd64" } }
    # The program has to be built with the same switches as the library
    $ninja = Get-Content "$deps\build_$a\build.ninja" -Raw
    $defines = ([regex]"(?m)^build CMakeFiles[/\\]torrent-rasterbar\.dir[^\n]*\n(?:  [^\n]*\n)*?  DEFINES = ([^\r\n]*)").Match($ninja).Groups[1].Value -replace '-DTORRENT_BUILDING\S*', ''
    if (!$defines) { throw "The switches of the library were not found" }
    $libs = (Get-ChildItem "$deps\$a\lib\*.lib" | ForEach-Object { "`"$($_.FullName)`"" }) -join " "
    Set-Content "$out\$a.cmd" ("@echo off`r`ncall `"$vs\VC\Auxiliary\Build\vcvarsall.bat`" $tools >nul`r`n" +
        "cl /nologo /std:c++20 /O2 /MT /EHsc /utf-8 /W0 $defines /I`"$deps\$a\include`" /I`"$deps\boost-1.90.0`" `"$root\Tests\engine.cpp`" " +
        "/Fo`"$out\$a.obj`" /Fe`"$out\engine_$a.exe`" /link $libs ws2_32.lib mswsock.lib iphlpapi.lib bcrypt.lib crypt32.lib dbghelp.lib advapi32.lib user32.lib") -Encoding ascii
    Write-Host "`n=== Building the test for $a" -ForegroundColor Green
    cmd.exe /c "$out\$a.cmd" | Out-Host
    if ($LASTEXITCODE) { $failed++; Write-Host "FAILED: it doesn't build" -ForegroundColor Red; continue }
    if ($a -eq "arm64" -and !$onArm) { Write-Host "Built. It can only run on an ARM PC"; continue }
    Write-Host "=== Running it" -ForegroundColor Green
    & "$out\engine_$a.exe" | Out-Host
    if ($LASTEXITCODE) { $failed++ }
}
if ($failed) { throw "$failed failed" }

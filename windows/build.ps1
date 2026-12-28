# Builds GreenRoom for Windows. First run deps.ps1 once, which makes the libraries.
#   build.ps1 [-Arch x64|arm64|all] [-Part engine|tests|app|all]
param([ValidateSet("x64", "arm64", "all")] [string] $Arch = "all", [ValidateSet("engine", "tests", "app", "all")] [string] $Part = "all")
$ErrorActionPreference = "Stop"
$root = $PSScriptRoot; $deps = "$root\deps"; $build = "$root\build"
$vs = & "${env:ProgramFiles(x86)}\Microsoft Visual Studio\Installer\vswhere.exe" -latest -property installationPath
$onArm = $env:PROCESSOR_ARCHITECTURE -eq "ARM64"
$msbuild = "$vs\MSBuild\Current\Bin\arm64\MSBuild.exe"
if (!$onArm -or !(Test-Path $msbuild)) { $msbuild = "$vs\MSBuild\Current\Bin\amd64\MSBuild.exe" }

function Build-Project($project, $a, $out) {
    & $msbuild $project /restore /v:m /nologo /p:Configuration=Release /p:Platform=$(if ($a -eq "arm64") { "ARM64" } else { "x64" }) "/p:OutDir=$out\" `
        "/p:BaseIntermediateOutputPath=$build\obj\$([IO.Path]::GetFileNameWithoutExtension($project))_$a\" | Out-Host
    if ($LASTEXITCODE) { throw "$project doesn't build for $a" }
    Copy-Item "$build\engine_$a\GreenRoomEngine.dll" $out -Force
}

foreach ($a in $(if ($Arch -eq "all") { "x64", "arm64" } else { $Arch })) {
    if ($Part -in "engine", "all") {
        $out = "$build\engine_$a"; New-Item -ItemType Directory -Force $out | Out-Null
        $tools = if ($onArm) { if ($a -eq "arm64") { "arm64" } else { "arm64_amd64" } } else { if ($a -eq "arm64") { "amd64_arm64" } else { "amd64" } }
        # It has to be built with the same switches as the library
        $ninja = Get-Content "$deps\build_$a\build.ninja" -Raw
        $defines = ([regex]"(?m)^build CMakeFiles[/\\]torrent-rasterbar\.dir[^\n]*\n(?:  [^\n]*\n)*?  DEFINES = ([^\r\n]*)").Match($ninja).Groups[1].Value -replace '-DTORRENT_BUILDING\S*', ''
        if (!$defines) { throw "The switches of the library were not found" }
        $libs = (Get-ChildItem "$deps\$a\lib\*.lib" | ForEach-Object { "`"$($_.FullName)`"" }) -join " "
        Set-Content "$out\build.cmd" ("@echo off`r`ncall `"$vs\VC\Auxiliary\Build\vcvarsall.bat`" $tools >nul`r`n" +
            "cl /nologo /LD /std:c++20 /O2 /Gy /MT /EHsc /utf-8 /W3 $defines /external:W0 /external:I`"$deps\$a\include`" /external:I`"$deps\boost-1.90.0`" " +
            "`"$root\Bridge\bridge.cpp`" /Fo`"$out\bridge.obj`" /Fe`"$out\GreenRoomEngine.dll`" /link /OPT:REF /OPT:ICF $libs " +
            "ws2_32.lib mswsock.lib iphlpapi.lib bcrypt.lib crypt32.lib dbghelp.lib advapi32.lib user32.lib") -Encoding ascii
        Write-Host "`n=== Engine for $a" -ForegroundColor Green
        cmd.exe /c "$out\build.cmd" | Out-Host
        if ($LASTEXITCODE) { throw "The engine doesn't build for $a" }
    }
    if ($Part -in "tests", "all") {
        Write-Host "`n=== Tests for $a" -ForegroundColor Green
        Build-Project "$root\Tests\Rules\Rules.csproj" $a "$build\tests_$a"
    }
    if ($Part -in "app", "all") {
        Write-Host "`n=== GreenRoom for $a" -ForegroundColor Green
        Build-Project "$root\GreenRoom.csproj" $a "$build\app_$a"
    }
}
Write-Host "Built" -ForegroundColor Green

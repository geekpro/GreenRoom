# Builds GreenRoom for Windows. First run deps.ps1 once, which makes the libraries.
#   build.ps1 [-Arch x64|arm64|all] [-Part engine|tests|app|setup|all]
# The setup is one file for both kinds of PC, in dist. It needs Inno Setup 7, and both apps built before
param([ValidateSet("x64", "arm64", "all")] [string] $Arch = "all", [ValidateSet("engine", "tests", "app", "setup", "all")] [string] $Part = "all")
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
if ($Part -in "setup", "all") {
    Write-Host "`n=== Setup" -ForegroundColor Green
    $lt = "$deps\libtorrent-rasterbar-2.1.3"; $channel = "$lt\deps\libdatachannel"
    $text = "GreenRoom is licensed under the GNU General Public License, version 3 or later. See LICENSE.txt.`r`nIt contains the following libraries.`r`n"
    foreach ($l in ("libtorrent 2.1.3", "$lt\COPYING"), ("libtorrent: further notices", "$lt\LICENSE"), ("Boost 1.90.0", "$deps\boost-1.90.0\LICENSE_1_0.txt"),
        ("OpenSSL 3.5.10, and Material Symbols (the icons, by Google)", "$deps\openssl_x64\LICENSE.txt"), ("libdatachannel", "$channel\LICENSE"),
        ("libjuice", "$channel\deps\libjuice\LICENSE"), ("usrsctp", "$channel\deps\usrsctp\LICENSE.md"), ("plog", "$channel\deps\plog\LICENSE")) {
        $text += "`r`n`r`n======== $($l[0]) ========`r`n`r`n" + ((Get-Content $l[1] -Encoding UTF8) -join "`r`n") + "`r`n"
    }
    [IO.File]::WriteAllText("$build\Licenses.txt", $text)
    $version = [regex]::Match((Get-Content "$root\Sources\Engine\Basics.cs" -Raw), 'Version = "([\d.]+)"').Groups[1].Value
    $inno = "$env:LOCALAPPDATA\Programs\Inno Setup 7\ISCC.exe", "$env:ProgramFiles\Inno Setup 7\ISCC.exe" | Where-Object { Test-Path $_ } | Select-Object -First 1
    if (!$inno) { throw "Inno Setup 7 is not installed" }
    & $inno /Qp "/DVersion=$version" "$root\setup.iss" | Out-Host
    if ($LASTEXITCODE) { throw "The setup doesn't build" }
    $file = "$root\dist\GreenRoom_${version}_Setup.exe"
    [IO.File]::WriteAllText("$file.sha256", "$((Get-FileHash $file).Hash.ToLower())  $(Split-Path $file -Leaf)`n")
    Write-Host "$file $([math]::Round((Get-Item $file).Length / 1MB, 1)) MB"
}
Write-Host "Built" -ForegroundColor Green

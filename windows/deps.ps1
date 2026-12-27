# Downloads the official sources of libtorrent, Boost and OpenSSL, checks them, and builds what GreenRoom needs
# into deps\x64 and deps\arm64. Only necessary once. Needs Visual Studio 2026 with C++ (x64 and ARM64).
#   .\deps.ps1 -DownloadOnly     only fetches everything into deps\download, e.g. to scan it first
#   .\deps.ps1                   builds both, or one of them: .\deps.ps1 -Arch x64
param([ValidateSet("x64", "arm64", "all")] [string] $Arch = "all", [switch] $DownloadOnly)
$ErrorActionPreference = "Stop"; $ProgressPreference = "SilentlyContinue"
$root = $PSScriptRoot; $deps = "$root\deps"; $down = "$deps\download"
New-Item -ItemType Directory -Force $down | Out-Null
$vs = & "${env:ProgramFiles(x86)}\Microsoft Visual Studio\Installer\vswhere.exe" -latest -property installationPath
$archs = if ($Arch -eq "all") { "x64", "arm64" } else { , $Arch }

function Run([string] $what, [scriptblock] $command) {
    Write-Host "`n=== $what" -ForegroundColor Green
    $start = Get-Date; & $command | Out-Host
    if ($LASTEXITCODE) { throw "$what failed ($LASTEXITCODE)" }
    Write-Host ("--- done in {0:n0} s" -f ((Get-Date) - $start).TotalSeconds) -ForegroundColor DarkGreen
}
function Fetch($file, $hash, $address) {
    $to = "$down\$file"
    if (!(Test-Path $to)) { Run "Downloading $file" { curl.exe -fL --retry 3 -sS -o $to $address } }
    if ((Get-FileHash $to -Algorithm SHA256).Hash -ne $hash) { throw "$file is not the file it should be" }
    Write-Host "$file is genuine"
}
Fetch "libtorrent-rasterbar-2.1.3.tar.gz" "de05681acc564651211b4351af7d633a7a225587f0604611d657729dec299ae6" `
    "https://github.com/arvidn/libtorrent/releases/download/v2.1.3/libtorrent-rasterbar-2.1.3.tar.gz"
Fetch "boost-1.90.0.tar.xz" "9e6bee9ab529fb2b0733049692d57d10a72202af085e553539a05b4204211a6f" `
    "https://github.com/boostorg/boost/releases/download/boost-1.90.0/boost-1.90.0-b2-nodocs.tar.xz"
Fetch "openssl-3.5.10.tar.gz" "809c73022dfbda5dc7c6c6908cb838d59cbbace61c02f4e6b5cbf0b3c456ca03" `
    "https://github.com/openssl/openssl/releases/download/openssl-3.5.10/openssl-3.5.10.tar.gz"
# Only for building OpenSSL
Fetch "strawberry-perl-5.42.3.1-64bit-portable.zip" "6a081a811781c30aca51dbc036afd93092af91e3297901f02c17043795a10690" `
    "https://github.com/StrawberryPerl/Perl-Dist-Strawberry/releases/download/SP_54231_64bit/strawberry-perl-5.42.3.1-64bit-portable.zip"
Fetch "nasm-2.16.03-win64.zip" "3ee4782247bcb874378d02f7eab4e294a84d3d15f3f6ee2de2f47a46aa7226e6" `
    "https://www.nasm.us/pub/nasm/releasebuilds/2.16.03/win64/nasm-2.16.03-win64.zip"
if ($DownloadOnly) { Write-Host "`nEverything is in $down" -ForegroundColor Green; exit 0 }

if (!(Test-Path "$deps\libtorrent-rasterbar-2.1.3")) { Run "Unpacking libtorrent" { tar.exe -xzf "$down\libtorrent-rasterbar-2.1.3.tar.gz" -C $deps } }
# Only the headers of Boost are needed, and its license
if (!(Test-Path "$deps\boost-1.90.0\LICENSE_1_0.txt")) {
    Run "Unpacking Boost" { tar.exe -xJf "$down\boost-1.90.0.tar.xz" -C $deps boost-1.90.0/boost boost-1.90.0/LICENSE_1_0.txt }
}
if (!(Test-Path "$deps\perl\perl\bin\perl.exe")) {
    New-Item -ItemType Directory -Force "$deps\perl" | Out-Null
    Run "Unpacking Perl" { tar.exe -xf "$down\strawberry-perl-5.42.3.1-64bit-portable.zip" -C "$deps\perl" }
}
if (!(Test-Path "$deps\nasm-2.16.03")) { Run "Unpacking NASM" { tar.exe -xf "$down\nasm-2.16.03-win64.zip" -C $deps } }
$cmake = "$vs\Common7\IDE\CommonExtensions\Microsoft\CMake"
foreach ($a in $archs) {
    $tools = if ($a -eq "arm64") { "arm64" } else { "arm64_amd64" }
    if ($env:PROCESSOR_ARCHITECTURE -eq "AMD64") { $tools = if ($a -eq "arm64") { "amd64_arm64" } else { "amd64" } }
    $setup = "@echo off`r`ncall `"$vs\VC\Auxiliary\Build\vcvarsall.bat`" $tools >nul`r`n" +
        "set `"PATH=$cmake\CMake\bin;$cmake\Ninja;$deps\perl\perl\bin;$deps\nasm-2.16.03;%PATH%`"`r`n"
    if (!(Test-Path "$deps\$a\lib\libssl.lib")) {
        # Each architecture needs a source folder of its own. Static, with the C++ runtime inside, like the app
        $source = "$deps\openssl_$a"
        if (!(Test-Path $source)) {
            New-Item -ItemType Directory $source | Out-Null
            Run "Unpacking OpenSSL for $a" { tar.exe -xzf "$down\openssl-3.5.10.tar.gz" --strip-components 1 -C $source }
        }
        $target = if ($a -eq "arm64") { "VC-WIN64-ARM" } else { "VC-WIN64A" }
        Set-Content "$deps\openssl_$a.cmd" ($setup + "cd /d `"$source`"`r`n" +
            "perl Configure $target no-shared no-tests no-apps no-docs no-legacy no-engine no-module --prefix=C:\GreenRoom --openssldir=C:\GreenRoom\ssl || exit /b 1`r`n" +
            "set CL=/MP`r`nnmake /nologo /s build_libs") -Encoding ascii
        Run "OpenSSL for $a" { cmd.exe /c "$deps\openssl_$a.cmd" }
        New-Item -ItemType Directory -Force "$deps\$a\lib", "$deps\$a\include" | Out-Null
        Copy-Item "$source\libssl.lib", "$source\libcrypto.lib" "$deps\$a\lib"
        Copy-Item "$source\include\openssl" "$deps\$a\include" -Recurse -Force
    }
    $options = "-G Ninja -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF -Dstatic_runtime=ON -DCMAKE_CXX_STANDARD=17 " +
        "-DCMAKE_POLICY_VERSION_MINIMUM=3.5 -DCMAKE_POLICY_DEFAULT_CMP0091=NEW -DCMAKE_MSVC_RUNTIME_LIBRARY=MultiThreaded " +
        "-DCMAKE_INSTALL_PREFIX=`"$deps\$a`" -DBoost_NO_BOOST_CMAKE=ON -DCMAKE_POLICY_DEFAULT_CMP0167=OLD -DBoost_INCLUDE_DIR=`"$deps\boost-1.90.0`" " +
        "-DOPENSSL_ROOT_DIR=`"$deps\$a`" -DOPENSSL_USE_STATIC_LIBS=ON -DOPENSSL_MSVC_STATIC_RT=ON"
    $line = "cmake -S `"$deps\libtorrent-rasterbar-2.1.3`" -B `"$deps\build_$a`" $options && cmake --build `"$deps\build_$a`" --target install"
    Set-Content "$deps\build_$a.cmd" ($setup + $line) -Encoding ascii
    Run "libtorrent for $a" { cmd.exe /c "$deps\build_$a.cmd" }
}
Write-Host "`nReady: $deps\x64 and $deps\arm64" -ForegroundColor Green

#!/bin/bash
# Downloads the official sources of libtorrent, Boost and OpenSSL, checks them, and builds what
# GreenRoom needs into deps/install. Only necessary once. Needs Apple's command line tools and CMake.
set -euo pipefail
cd "$(dirname "$0")"
export MACOSX_DEPLOYMENT_TARGET=27.0
CMAKE="${CMAKE:-$(PATH="$PATH:/opt/homebrew/bin:/usr/local/bin:/Applications/CMake.app/Contents/bin" command -v cmake || true)}"
[ -n "$CMAKE" ] || { echo "CMake is missing. Get it from https://cmake.org/download"; exit 1; }
JOBS="$(sysctl -n hw.ncpu)"
D="$PWD/deps"; I="$D/install"
mkdir -p "$D/download" "$I"

fetch() { # file, SHA-256, address
    local file="$D/download/$1"
    if ! echo "$2  $file" | shasum -a 256 -c - >/dev/null 2>&1; then
        curl -fL --retry 3 -o "$file" "$3"
        echo "$2  $file" | shasum -a 256 -c -
    fi
}
fetch libtorrent-rasterbar-2.1.3.tar.gz de05681acc564651211b4351af7d633a7a225587f0604611d657729dec299ae6 \
    https://github.com/arvidn/libtorrent/releases/download/v2.1.3/libtorrent-rasterbar-2.1.3.tar.gz
fetch openssl-3.5.10.tar.gz 809c73022dfbda5dc7c6c6908cb838d59cbbace61c02f4e6b5cbf0b3c456ca03 \
    https://github.com/openssl/openssl/releases/download/openssl-3.5.10/openssl-3.5.10.tar.gz
fetch boost-1.90.0.tar.xz 9e6bee9ab529fb2b0733049692d57d10a72202af085e553539a05b4204211a6f \
    https://github.com/boostorg/boost/releases/download/boost-1.90.0/boost-1.90.0-b2-nodocs.tar.xz

[ -d "$D/libtorrent-rasterbar-2.1.3" ] || tar -xzf "$D/download/libtorrent-rasterbar-2.1.3.tar.gz" -C "$D"
[ -d "$D/openssl-3.5.10" ] || tar -xzf "$D/download/openssl-3.5.10.tar.gz" -C "$D"
# Only the headers of Boost are needed, and its license
[ -f "$D/boost-1.90.0/LICENSE_1_0.txt" ] || tar -xJf "$D/download/boost-1.90.0.tar.xz" -C "$D" boost-1.90.0/boost boost-1.90.0/LICENSE_1_0.txt

if [ ! -f "$I/lib/libssl.a" ]; then
    # The folder with a space in its name confuses OpenSSL's installer, so only the results are copied.
    # macOS keeps its trusted certificates in /private/etc/ssl/cert.pem
    (cd "$D/openssl-3.5.10"
     ./Configure darwin64-arm64-cc no-shared no-tests no-apps no-docs no-legacy no-engine no-module \
         --prefix=/usr/local/greenroom --openssldir=/private/etc/ssl > configure.log
     make -j"$JOBS" build_libs > build.log 2>&1)
    mkdir -p "$I/lib" "$I/include"
    cp "$D/openssl-3.5.10/libssl.a" "$D/openssl-3.5.10/libcrypto.a" "$I/lib/"
    cp -R "$D/openssl-3.5.10/include/openssl" "$I/include/"
fi

if [ ! -f "$I/lib/libtorrent-rasterbar.a" ]; then
    B="$D/build-libtorrent"
    # Otherwise the paths of this computer would be in the finished app
    # (in a file of its own, because CMake can't handle spaces in a path here)
    HIDE_FILE="$(mktemp /tmp/greenroom.XXXXXX)"
    echo "-ffile-prefix-map=${D// /\\ }=deps" > "$HIDE_FILE"
    HIDE="--config=$HIDE_FILE"
    "$CMAKE" -S "$D/libtorrent-rasterbar-2.1.3" -B "$B" -DCMAKE_BUILD_TYPE=Release \
        -DCMAKE_OSX_ARCHITECTURES=arm64 -DCMAKE_OSX_DEPLOYMENT_TARGET=27.0 -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
        -DBUILD_SHARED_LIBS=OFF -DCMAKE_CXX_STANDARD=17 -DCMAKE_C_FLAGS="$HIDE" -DCMAKE_CXX_FLAGS="$HIDE" -DCMAKE_INSTALL_PREFIX="$I" \
        -DBoost_NO_BOOST_CMAKE=ON -DCMAKE_POLICY_DEFAULT_CMP0167=OLD -DBoost_INCLUDE_DIR="$D/boost-1.90.0" \
        -DCMAKE_IGNORE_PREFIX_PATH="/opt/homebrew;/usr/local" \
        -DOPENSSL_ROOT_DIR="$I" -DOPENSSL_USE_STATIC_LIBS=ON -DOPENSSL_INCLUDE_DIR="$I/include" \
        -DOPENSSL_SSL_LIBRARY="$I/lib/libssl.a" -DOPENSSL_CRYPTO_LIBRARY="$I/lib/libcrypto.a" \
        > "$D/configure-libtorrent.log" 2>&1
    "$CMAKE" --build "$B" -j"$JOBS" > "$D/build-libtorrent.log" 2>&1
    rm "$HIDE_FILE"
    cp -R "$D/libtorrent-rasterbar-2.1.3/include/libtorrent" "$I/include/"
    find "$B" -name '*.a' ! -name 'libtorrent-rasterbar.a' -exec cp {} "$I/lib/" \;
    cp "$B/libtorrent-rasterbar.a" "$I/lib/"
fi
echo "Libraries are ready:"; ls "$I/lib"

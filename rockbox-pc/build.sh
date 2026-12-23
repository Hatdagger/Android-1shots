#!/bin/bash
# Builds RockboxPC.exe from Rockbox 4.0. Usage: build.sh <work folder> <version>
# Needs: mingw-w64 (i686), libz-mingw-w64-dev, librsvg2-bin, imagemagick, perl, python3
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
mkdir -p "$1"; work=$(cd "$1" && pwd); version=$2
rockbox=e094c599fa60236527f9e272e0b8309d7696e399
sdl=2.32.10
sdl_sha=83a5d74012311edc3c0d40ea6faecbe57ad692aa033fa5dc273cc937e3938ff2

cd "$work"
curl -sSfL -o sdl.tgz "https://github.com/libsdl-org/SDL/releases/download/release-$sdl/SDL2-devel-$sdl-mingw.tar.gz"
echo "$sdl_sha  sdl.tgz" | sha256sum -c
tar xzf sdl.tgz
export PATH="$work/SDL2-$sdl/i686-w64-mingw32/bin:$PATH"

rm -rf rockbox build inst
git clone -q --depth 1 -c core.autocrlf=false -b v4.0-final https://github.com/Rockbox/rockbox.git rockbox
[ "$(git -C rockbox rev-parse HEAD)" = "$rockbox" ]
git -C rockbox apply --whitespace=nowarn "$here/rockbox-4.0.patch"
cp "$here"/src/* rockbox/uisimulator/common/
rsvg-convert "$here/ipod-body.svg" | convert - -background white -flatten -type truecolor \
    BMP3:rockbox/uisimulator/bitmaps/UI-ipodvideo.bmp

mkdir build; cd build
../rockbox/tools/configure --target=ipodvideo --ram=32 --type=AWs --no-ccache </dev/null
make -j"$(nproc)" > make.log 2>&1 || { tail -40 make.log; exit 1; }
make fullinstall PREFIX="$work/inst" > /dev/null

# Pack codecs and plugins into the exe and link it again
python3 "$here/pack.py" ../inst/.rockbox UI256.bmp "$here/icon.ico" "$PWD" i686-w64-mingw32-strip "$version"
i686-w64-mingw32-windres rockboxpc.rc -O coff -o rockboxpc-res.o
rm rockboxui.exe
make >> make.log 2>&1 || { tail -40 make.log; exit 1; }
i686-w64-mingw32-strip -s -o ../RockboxPC.exe rockboxui.exe
# Have Windows run it from memory rather than from the iPod's disk
python3 - ../RockboxPC.exe <<'P'
import struct, sys
d = bytearray(open(sys.argv[1], 'rb').read())
o = struct.unpack_from('<I', d, 60)[0] + 22
struct.pack_into('<H', d, o, struct.unpack_from('<H', d, o)[0] | 0x0C00)
open(sys.argv[1], 'wb').write(d)
P
ls -l ../RockboxPC.exe

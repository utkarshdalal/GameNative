#!/bin/sh
# Builds gw2pad_mumble.exe (x86-64 Windows, no C runtime) and copies it into the app's assets.
set -e
cd "$(dirname "$0")"
llvm-lib /def:kernel32.def /machine:x64 /out:kernel32.lib >/dev/null
clang --target=x86_64-pc-windows-msvc -O2 -ffreestanding -fno-builtin -fno-stack-protector -mno-stack-arg-probe -c gw2pad_mumble.c -o gw2pad_mumble.obj
lld-link /nologo /subsystem:windows /entry:start /nodefaultlib /out:gw2pad_mumble.exe gw2pad_mumble.obj kernel32.lib
cp gw2pad_mumble.exe ../../app/src/main/assets/gw2/gw2pad_mumble.exe
rm -f gw2pad_mumble.obj kernel32.lib kernel32.exp

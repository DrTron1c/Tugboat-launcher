#!/bin/sh
# Builds steam_api64.dll (Windows x64, no C runtime) with clang + lld. Run from this folder.
set -e
python3 gen.py
llvm-lib /def:kernel32.def /machine:x64 /out:kernel32.lib >/dev/null
CFLAGS="--target=x86_64-pc-windows-msvc -O2 -ffreestanding -fno-builtin -fno-stack-protector -mno-stack-arg-probe -Wall -Wno-unused-parameter"
clang $CFLAGS -c shim_core.c -o shim_core.o
clang $CFLAGS -c stubs.c -o stubs.o
lld-link /dll /noentry /nodefaultlib /machine:x64 /def:steam_api64.def /out:steam_api64.dll shim_core.o stubs.o kernel32.lib
rm -f shim_core.o stubs.o kernel32.lib steam_api64.lib steam_api64.exp

#!/bin/bash
# stage_console_tools.sh <Termux usr tree> <Android recompiler> <output dir>
# The inputs for the andr36oid image are documented in the toolchain notice.
set -euo pipefail

prefix=${1:?Termux usr tree}
recompiler=${2:?ARM64 Android recompiler}
out=${3:?output directory}
mkdir -p "$out/lib" "$out/resource/include"
install -m 755 "$recompiler" "$out/3dsrecomp"
install -m 755 "$prefix/bin/clang" "$out/clang"
install -m 755 "$prefix/bin/ld.lld" "$out/ld.lld"
for name in libclang-cpp.so libLLVM.so libc++_shared.so libffi.so libzstd.so.1; do
    install -m 644 "$prefix/lib/$name" "$out/lib/$name"
    patchelf --set-rpath '$ORIGIN' "$out/lib/$name"
done
for name in clang ld.lld; do
    patchelf --set-rpath '$ORIGIN/lib' "$out/$name"
done
patchelf --replace-needed libz.so.1 libz.so "$out/ld.lld"
patchelf --replace-needed libz.so.1 libz.so "$out/lib/libLLVM.so"
patchelf --replace-needed libxml2.so.16 libxml2.so "$out/lib/libLLVM.so"
install -m 644 "$prefix/lib/clang/21/include/stdint.h" "$out/resource/include/stdint.h"

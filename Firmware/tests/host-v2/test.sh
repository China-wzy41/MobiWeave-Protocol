#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
out=build/MobiWeaveV2/host
mkdir -p "$out"
python3 tests/host-v2/vectors.py > "$out/vectors.h"
flags=(-std=c++17 -Wall -Wextra -Werror -pedantic -O1 -g "-I$out" -Inodes/MobiWeaveV2)
if [[ "${SANITIZE:-1}" == 1 ]]; then
  flags+=(-fsanitize=address,undefined -fno-omit-frame-pointer -fno-sanitize-recover=all -no-pie)
fi
"${CXX:-g++}" "${flags[@]}" nodes/MobiWeaveV2/{Wire,Routes,Network,Board,Phone}.cpp \
  tests/host-v2/test.cpp -o "$out/protocol-tests"
"$out/protocol-tests"

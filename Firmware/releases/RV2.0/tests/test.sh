#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p build
python3 tests/vectors.py >build/vectors.h
flags=(-std=c++17 -Wall -Wextra -Werror -pedantic -O1 -g -Ibuild -IMobiWeaveV2)
if [[ "${SANITIZE:-1}" == 1 ]]; then
  flags+=(-fsanitize=address,undefined -fno-omit-frame-pointer -fno-sanitize-recover=all -no-pie)
fi
"${CXX:-g++}" "${flags[@]}" MobiWeaveV2/{Wire,Routes,Network,Board,Phone}.cpp tests/test.cpp -o build/protocol-tests
build/protocol-tests

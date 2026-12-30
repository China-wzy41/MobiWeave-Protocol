#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p build
python3 tests/vectors.py >build/vectors.h
flags=(-std=c++17 -Wall -Wextra -Werror -pedantic -O1 -g -Ibuild -IMobiWeaveV2)
if [[ "${SANITIZE:-1}" == 1 ]]; then
  flags+=(-fsanitize=address,undefined -fno-omit-frame-pointer -fno-sanitize-recover=all -no-pie)
fi
sources=(MobiWeaveV2/{Wire,Routes,Network,Board,Phone,Monitor}.cpp)
"${CXX:-g++}" "${flags[@]}" "${sources[@]}" tests/test.cpp -o build/protocol-tests
build/protocol-tests
"${CXX:-g++}" "${flags[@]}" -Itests/mock "${sources[@]}" tests/diagnostics.cpp -o build/diag-tests
build/diag-tests
"${CXX:-g++}" "${flags[@]}" -Itests/mock -DCONFIG_IDF_TARGET_ESP32S3=1 "${sources[@]}" \
  MobiWeaveV2/Hardware.cpp tests/serial_loop.cpp -o build/serial-tests
build/serial-tests
build/serial-tests fail-readback

#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ $# -gt 1 || "${1:-16}" != 16 ]]; then
  echo 'RV2.2 targets ESP32-S3 N16R8 only. Use: bash tools/build.sh' >&2
  exit 2
fi
board="esp32:esp32:esp32s3:FlashSize=16M,PartitionScheme=app3M_fat9M_16MB,FlashMode=qio,PSRAM=opi,USBMode=hwcdc,CDCOnBoot=default"
echo "$board"
arduino-cli compile --fqbn "$board" --jobs 2 --warnings all --build-path "$PWD/build/16M" MobiWeaveV2

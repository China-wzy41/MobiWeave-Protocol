#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../../.."
size="${1:-8}"
case "$size" in
  8) scheme=default_8MB ;;
  16) scheme=app3M_fat9M_16MB ;;
  *) echo "Use build.sh 8 or build.sh 16" >&2;exit 2 ;;
esac
board="esp32:esp32:esp32s3:FlashSize=${size}M,PartitionScheme=${scheme},FlashMode=qio,PSRAM=opi,USBMode=hwcdc,CDCOnBoot=default"
echo "$board"
arduino-cli compile --fqbn "$board" --jobs 2 --warnings all --build-path "$PWD/build/MobiWeaveV2/${size}M" nodes/MobiWeaveV2

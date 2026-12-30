#pragma once
// ESP32-S3 N16R8 / ESP32S3 Dev Module, DX-LR22 transparent UART.
namespace pins {
constexpr int RadioRx = 18, RadioTx = 17, Button = 0;
constexpr unsigned RadioBaud = 9600, ConsoleBaud = 115200;
constexpr int Rgb = 48; // WS2812. Use 38 on boards wired that way, -1 to disable.
} // namespace pins

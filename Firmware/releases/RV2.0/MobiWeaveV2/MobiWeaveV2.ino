// MobiWeave V2 • ESP32-S3 • Arduino-ESP32 3.3.4
// Each board runs the same code. Provision its role and address over BLE.
#include "Hardware.h"

void setup() { hardware::begin(); }
void loop() { hardware::console(); }

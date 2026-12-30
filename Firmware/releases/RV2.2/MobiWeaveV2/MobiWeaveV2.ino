// MobiWeave RV2.2 • ESP32-S3 • V2 protocol • console: 115200, help
// Each board runs the same code. Provision its role and address over BLE.
#include "Hardware.h"

void setup() { hardware::begin(); }
void loop() { hardware::console(); }

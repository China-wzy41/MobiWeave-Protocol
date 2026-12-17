// MobiWeave RV2.0 DIAG v1 • ESP32-S3 • 115200 baud
// Send D to replay the boot report. No additional NVS writes for diagnostics.
#include "Hardware.h"

void setup() { hardware::begin(); }
void loop() { hardware::console(); }

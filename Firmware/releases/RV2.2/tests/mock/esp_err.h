#pragma once
using esp_err_t = int;
constexpr esp_err_t ESP_OK = 0, ESP_FAIL = -1;
constexpr esp_err_t ESP_ERR_NVS_NOT_FOUND = 0x1102, ESP_ERR_NVS_INVALID_LENGTH = 0x110c;
inline const char* esp_err_to_name(esp_err_t rc) {
  return rc == ESP_ERR_NVS_NOT_FOUND ? "ESP_ERR_NVS_NOT_FOUND" :
         rc == ESP_ERR_NVS_INVALID_LENGTH ? "ESP_ERR_NVS_INVALID_LENGTH" : "ESP_FAIL";
}

#pragma once
#include "mw_wire.h"
#include <cstdint>
namespace diag {
constexpr const char* kVersion="1.1.3-relay-retry";
void begin();
void event(const char* name,const char* format,...) __attribute__((format(printf,2,3)));
inline void event(const char* name) { event(name,"%s",""); }
void drain();
void payload(const mw::DataFrame& d);
void raw(const char* direction,const uint8_t* bytes,size_t len);
void setRaw(bool enabled);
bool rawEnabled();
void setPayload(bool enabled);
bool payloadEnabled();
uint64_t dropped();
unsigned queued();
uint64_t nowMs();
}  // namespace diag

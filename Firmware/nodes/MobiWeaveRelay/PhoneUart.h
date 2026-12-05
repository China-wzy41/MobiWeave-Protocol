#pragma once

#include "RelayNode.h"

namespace phone {

using Submit = mw::SubmitResult (*)(uint16_t destination, uint8_t payloadType,
                                    const uint8_t* payload, size_t length);
void begin(Submit submit);
mw::PhoneResult notify(const mw::DataFrame& data);
void status();

// Bytes actually written to the TX notification: one complete V1 DATA frame.
// The phone app decodes this frame. An 8-byte position is the payload inside it.
inline size_t notifyBytes(const mw::DataFrame& data, uint8_t* out, size_t capacity) {
  return mw::encodeData(data, out, capacity);
}

}  // namespace phone

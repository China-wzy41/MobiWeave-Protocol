#pragma once
#include <cstddef>
#include <cstdint>
namespace mw {
// Complete lines only; an overlong command is discarded as a whole.
class ConsoleInput {
 public:
  template<class Callback> void feed(char c,uint64_t now,Callback emit) {
    last_=now;
    if(c=='\r' || c=='\n') {
      if(!discard_ && used_) { line_[used_]=0; emit(line_); }
      used_=0; discard_=false; return;
    }
    if(discard_) return;
    if(c=='?' && !used_) { emit("status"); return; }
    if(c=='\b' || c==127) { if(used_) --used_; return; }
    if(static_cast<unsigned char>(c)<32) return;
    if(used_==sizeof(line_)-1) { used_=0; discard_=true; emit("__overflow"); return; }
    line_[used_++]=c;
  }
  template<class Callback> void poll(uint64_t now,Callback emit) {
    if((used_ || discard_) && now-last_>=5000) {
      used_=0; discard_=false; emit("__timeout");
    }
  }
 private:
  char line_[192]{};
  size_t used_=0;
  bool discard_=false;
  uint64_t last_=0;
};
}

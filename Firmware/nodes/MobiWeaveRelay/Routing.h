#pragma once

#include <array>
#include <cstddef>
#include <cstdint>

namespace mw {

struct NodeProfile {
  uint16_t id;
  const char* bleName;   // nullptr for a relay without a local phone
  uint16_t defaultPeer;  // initial destination for BLE writes
};
struct RadioLink { uint16_t a, b; };
struct Route { uint16_t destination, nextHop, distance; };  // zero means unreachable

constexpr bool validAddress(uint16_t id) { return id != 0 && id != UINT16_MAX; }

template<size_t N>
constexpr size_t nodeIndex(const NodeProfile (&nodes)[N], uint16_t id) {
  for (size_t i = 0; i < N; ++i) if (nodes[i].id == id) return i;
  return N;
}

template<size_t N, size_t E>
constexpr bool validPlan(const NodeProfile (&nodes)[N], const RadioLink (&links)[E]) {
  for (size_t i = 0; i < N; ++i) {
    const NodeProfile& p = nodes[i];
    if (!validAddress(p.id) || nodeIndex(nodes, p.id) != i) return false;
    if (p.bleName) {
      const size_t dest = nodeIndex(nodes, p.defaultPeer);
      if (dest == N || dest == i || !nodes[dest].bleName) return false;
    }
  }
  for (const auto& link : links) {
    if (link.a == link.b || nodeIndex(nodes, link.a) == N || nodeIndex(nodes, link.b) == N) return false;
  }
  return true;
}

// Breadth-first search on the configured undirected links. Equal-length paths
// use link declaration order. Only the resulting next-hop table is needed on air.
template<size_t N, size_t E>
constexpr std::array<Route, N> buildRoutes(uint16_t local, const NodeProfile (&nodes)[N],
                                           const RadioLink (&links)[E]) {
  std::array<Route, N> routes{};
  std::array<size_t, N> queue{};
  for (size_t i = 0; i < N; ++i) routes[i].destination = nodes[i].id;
  const size_t root = nodeIndex(nodes, local);
  if (root == N) return routes;
  size_t head = 0, tail = 0;
  queue[tail++] = root;
  while (head < tail) {
    const size_t here = queue[head++];
    for (const auto& link : links) {
      uint16_t peer = 0;
      if (link.a == nodes[here].id) peer = link.b;
      else if (link.b == nodes[here].id) peer = link.a;
      else continue;
      const size_t next = nodeIndex(nodes, peer);
      if (next == N || next == root || routes[next].nextHop != 0) continue;
      routes[next].nextHop = here == root ? peer : routes[here].nextHop;
      routes[next].distance = routes[here].distance + 1;
      queue[tail++] = next;
    }
  }
  return routes;
}

class RoutingTable {
 public:
  template<size_t N>
  explicit constexpr RoutingTable(const std::array<Route, N>& routes)
      : routes_(routes.data()), count_(N) {}
  const Route* find(uint16_t destination) const {
    for (size_t i = 0; i < count_; ++i) {
      if (routes_[i].destination == destination) return &routes_[i];
    }
    return nullptr;
  }
  uint16_t nextHop(uint16_t destination) const {
    const Route* route = find(destination);
    return route ? route->nextHop : 0;
  }
 private:
  const Route* routes_;
  size_t count_;
};

}  // namespace mw

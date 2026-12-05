#pragma once

#include "Routing.h"

// Set this for each board (or compile with -DMW_NODE_ID=<id>).
#ifndef MW_NODE_ID
#define MW_NODE_ID 2
#endif

namespace config {
constexpr mw::NodeProfile nodes[] = {
    // id, BLE name, default phone destination
    {1, "MobiWeave-A", 3},
    {2, nullptr,       0},  // C
    {3, "MobiWeave-B", 1},
};
constexpr mw::RadioLink links[] = {{1, 2}, {2, 3}};

static_assert(mw::validPlan(nodes, links), "Invalid node or radio link configuration");
static_assert(MW_NODE_ID > 0 && MW_NODE_ID < UINT16_MAX, "Reserved or out-of-range node ID");
constexpr size_t localIndex = mw::nodeIndex(nodes, MW_NODE_ID);
static_assert(localIndex < sizeof(nodes) / sizeof(nodes[0]), "MW_NODE_ID is missing from nodes");
constexpr auto local = nodes[localIndex];
constexpr auto routes = mw::buildRoutes(local.id, nodes, links);
constexpr bool reachablePhone(uint16_t id) {
  const size_t i = mw::nodeIndex(nodes, id);
  return i < routes.size() && nodes[i].bleName && routes[i].distance > 0 && routes[i].distance <= UINT8_MAX;
}
static_assert(!local.bleName || reachablePhone(local.defaultPeer), "Default phone destination is unreachable");
}  // namespace config

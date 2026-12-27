// SPDX-License-Identifier: AGPL-3.0-or-later
#pragma once
#include <cstdint>
#include <vector>

namespace footsy {
constexpr int units = 32768; // integer XY units per mm for unpainted topology
constexpr int maxEdges = 8192;
struct Segment {
    int32_t x1,y1,x2,y2;
    uint64_t start,end; // original mesh vertex or undirected mesh edge
};
int walls(const std::vector<Segment>& input, float z, const std::vector<float>& offsets,
          uint8_t* dst, int capacity, int& loops);
}

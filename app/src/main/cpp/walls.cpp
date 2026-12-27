// SPDX-License-Identifier: AGPL-3.0-or-later
#include "walls.hpp"
#include <clipper2/clipper.h>
#include <cstring>
#include <map>

namespace footsy {
namespace {
using namespace Clipper2Lib;
using Key = uint64_t;
struct Node {
    int edges[2] = {-1,-1};
    int degree = 0;
    bool add(int i) {
        if (degree >= 2) return false;
        edges[degree++] = i;
        return true;
    }
};

// Only accept closed rings. No nearest-endpoint stitching between islands.
// Winding may be flipped by an instance transform, so follow undirected edges.
bool join(const std::vector<Segment>& input, Paths64& rings) {
    std::map<Key,Node> graph;
    const int n = int(input.size());
    for (int i=0;i<n;++i) {
        const auto& s = input[i];
        if (!graph[s.start].add(i) || !graph[s.end].add(i)) return false;
    }
    for (const auto& entry : graph) if (entry.second.degree != 2) return false;
    std::vector<bool> visited(n,false);
    for (int i=0;i<n;++i) {
        if (visited[i]) continue;
        const Key first = input[i].start;
        Key current = first;
        int edge = i;
        Path64 ring;
        do {
            if (visited[edge]) return false;
            visited[edge] = true;
            const auto& s = input[edge];
            const bool forward = current==s.start;
            ring.emplace_back(forward?s.x1:s.x2,forward?s.y1:s.y2);
            current = forward?s.end:s.start;
            const auto& node = graph.at(current);
            edge = node.edges[0]==edge ? node.edges[1] : node.edges[0];
        } while (current != first);
        if (ring.size()<3 || Area(ring)==0) return false;
        rings.push_back(std::move(ring));
    }
    return true;
}
}

// All distances are absolute insets from the same boundary to avoid accumulating
// rounding error across passes. Slot -2 is the exterior, -3 is an inner wall.
int walls(const std::vector<Segment>& input, float z, const std::vector<float>& offsets,
          uint8_t* dst, int capacity, int& loops) {
    using namespace Clipper2Lib;
    if (input.empty()) return 0;
    Paths64 rings;
    if (!join(input,rings)) return -2;
    Clipper64 clip;
    clip.AddSubject(rings);
    Paths64 outlines;
    if (!clip.Execute(ClipType::Union, FillRule::EvenOdd, outlines) || outlines.empty()) return -2;
    ClipperOffset inset(2.0,0.01*units);
    inset.AddPaths(outlines,JoinType::Miter,EndType::Polygon);
    int count = 0;
    for (size_t i=0;i<offsets.size();++i) {
        Paths64 result;
        inset.Execute(-double(offsets[i])*units,result);
        if (inset.ErrorCode()) return -2;
        if (result.empty()) break;
        const float tag = i==0 ? -2.f : -3.f;
        for (const auto& path : result) {
            if (path.size()<3) continue;
            ++loops;
            auto a = path.back();
            constexpr float coordScale = 64.f/units;
            for (const auto& b : path) {
                if (count>=capacity) return -1;
                if (a==b) continue;
                const float line[] = {a.x*coordScale,a.y*coordScale,z*64,tag,
                                      b.x*coordScale,b.y*coordScale,z*64,tag};
                std::memcpy(dst+32*count,line,sizeof(line));
                ++count;
                a=b;
            }
        }
    }
    return count;
}
}

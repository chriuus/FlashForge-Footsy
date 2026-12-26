// SPDX-License-Identifier: AGPL-3.0-or-later
#include <jni.h>
#include <algorithm>
#include <array>
#include <cassert>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstring>

namespace {
using coord_t = int32_t;
using std::floor;
using std::size_t;
struct Point {
    coord_t px = 0, py = 0;
    coord_t &x() { return px; }
    coord_t &y() { return py; }
    bool operator==(const Point &p) const { return px == p.px && py == p.py; }
};
struct IntersectionPoint : Point {
    int point_id = -1, edge_id = -1;
};
struct IntersectionLine {
    enum class FacetEdgeType { General, Top, Bottom, Horizontal };
    FacetEdgeType edge_type = FacetEdgeType::General;
    Point a, b;
    int a_id = -1, b_id = -1, edge_a_id = -1, edge_b_id = -1;
};
struct stl_vertex {
    float px, py, pz;
    float x() const { return px; }
    float y() const { return py; }
    float z() const { return pz; }
};
using stl_triangle_vertex_indices = std::array<int,3>;
struct Vec3i32 { int operator()(int k) const { return k; } };

#include "orca_facet.inc"

// Preview vertices have 64 units/mm. Scale XY up for the slicer's integer
// intersection rounding. Z and output coordinates stay in preview units.
constexpr int scale = 256;
struct Packed { int16_t x, y, z, slot; };
static_assert(sizeof(Packed)==8);
stl_vertex vertex(Packed p) {
    return {float(p.x*scale),float(p.y*scale),float(p.z)};
}
}

// Output contains two XYZS float vertices per segment, S = source paint ID.
// No pointers retained between calls. Fail the whole plane if capacity runs out.
extern "C" JNIEXPORT jint JNICALL
Java_org_footsy_app_Geometry_section(JNIEnv* env, jobject, jobject input, jfloat mm, jobject output) {
    const jlong size = env->GetDirectBufferCapacity(input);
    const jlong capacity = env->GetDirectBufferCapacity(output);
    if (size<=0 || size%24 || size>120000000 || capacity<32 || capacity>16777216 ||
        !std::isfinite(mm) || std::abs(mm)>511.f) return -1;
    auto* src = static_cast<const uint8_t*>(env->GetDirectBufferAddress(input));
    auto* dst = static_cast<uint8_t*>(env->GetDirectBufferAddress(output));
    if (!src || !dst || src==dst) return -1;
    const float z = mm*64;
    int count=0;
    for (jlong offset=0; offset<size; offset+=24) {
        Packed v[3];
        std::memcpy(v,src+offset,sizeof(v));
        const int low = v[1].z<v[0].z ? (v[2].z<v[1].z ? 2 : 1) : (v[2].z<v[0].z ? 2 : 0);
        if (z<=v[low].z || z>std::max({v[0].z,v[1].z,v[2].z})) continue;
        stl_vertex triangle[3]={vertex(v[0]),vertex(v[1]),vertex(v[2])};
        IntersectionLine line;
        if (slice_facet(z,triangle,{0,1,2},{},low,false,line)!=FacetSliceType::Slicing ||
            line.a==line.b) continue;
        if (count>=capacity/32 || v[0].slot<1 || v[0].slot>272) return -1;
        const float slot = float(v[0].slot);
        const float segment[8] = {float(line.a.px)/scale,float(line.a.py)/scale,z,slot,
                                  float(line.b.px)/scale,float(line.b.py)/scale,z,slot};
        std::memcpy(dst+count*32,segment,sizeof(segment));
        ++count;
    }
    return count;
}

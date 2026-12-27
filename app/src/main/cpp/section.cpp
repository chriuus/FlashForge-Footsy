// SPDX-License-Identifier: AGPL-3.0-or-later
#include <jni.h>
#include <algorithm>
#include <array>
#include <cassert>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <stdexcept>
#include "walls.hpp"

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

// Use the original indexed facets before paint subdivision or 1/64 mm display
// quantization. Shared edges are intersected in consistent source index order.
extern "C" JNIEXPORT jint JNICALL
Java_org_footsy_app_Geometry_wallPaths(JNIEnv* env, jobject, jobject points, jobject faces,
                                      jfloat mm, jfloatArray inset, jobject output, jintArray stats) {
    using namespace footsy;
    try {
        const jlong nv = env->GetDirectBufferCapacity(points);
        const jlong nf = env->GetDirectBufferCapacity(faces);
        const jlong bytes = env->GetDirectBufferCapacity(output);
        const int passes = env->GetArrayLength(inset);
        if (nv<=0 || nv%12 || nv>750000*12 || nf<=0 || nf%16 || nf>1200000*16 ||
            bytes<32 || bytes>4194304 || !std::isfinite(mm) || std::abs(mm)>511 ||
            passes<1 || passes>8 || env->GetArrayLength(stats)<1) return -1;
        auto* xyz = static_cast<const uint8_t*>(env->GetDirectBufferAddress(points));
        auto* ids = static_cast<const uint8_t*>(env->GetDirectBufferAddress(faces));
        auto* dst = static_cast<uint8_t*>(env->GetDirectBufferAddress(output));
        if (!xyz || !ids || !dst || xyz==dst || ids==dst) return -1;
        std::vector<float> offsets(passes);
        env->GetFloatArrayRegion(inset,0,passes,offsets.data());
        if (env->ExceptionCheck()) return -1;
        for (int i=0;i<passes;++i) {
            if (!(offsets[i]>0 && offsets[i]<=12) || (i>0 && offsets[i]<=offsets[i-1])) return -1;
        }
        std::vector<Segment> lines;
        for (jlong off=0;off<nf;off+=16) {
            stl_triangle_vertex_indices indices;
            std::memcpy(indices.data(),ids+off,12);
            stl_vertex v[3];
            for (int k=0;k<3;++k) {
                if (indices[k]<0 || indices[k]>=nv/12) return -1;
                float p[3];
                std::memcpy(p,xyz+12*indices[k],12);
                for (float c:p) if (!std::isfinite(c) || std::abs(c)>511) return -1;
                v[k]={p[0]*units,p[1]*units,p[2]};
            }
            const int low = v[1].z()<v[0].z() ? (v[2].z()<v[1].z()?2:1) : (v[2].z()<v[0].z()?2:0);
            if (mm<=v[low].z() || mm>std::max({v[0].z(),v[1].z(),v[2].z()})) continue;
            if (indices[0]==indices[1] || indices[1]==indices[2] || indices[0]==indices[2]) continue;
            IntersectionLine line;
            if (slice_facet(mm,v,indices,{},low,false,line)!=FacetSliceType::Slicing) continue;
            if (lines.size()>=maxEdges) return -1;
            // Distinct edges can intersect the plane within a single XY grid cell.
            // Keep the connector even if its rounded endpoints coincide.
            auto key = [&](int vertexId,int edge) -> uint64_t {
                if (vertexId >= 0) return (uint64_t(vertexId)<<32) | uint32_t(vertexId);
                if (edge<0 || edge>2) throw std::out_of_range("facet edge");
                int a = indices[edge], b = indices[(edge+1)%3];
                return (uint64_t(std::min(a,b))<<32) | uint32_t(std::max(a,b));
            };
            lines.push_back({line.a.px,line.a.py,line.b.px,line.b.py,
                             key(line.a_id,line.edge_a_id),key(line.b_id,line.edge_b_id)});
        }
        int loops = 0;
        int result = walls(lines,mm,offsets,dst,int(bytes/32),loops);
        jint value = result < 0 ? 0 : loops;
        env->SetIntArrayRegion(stats,0,1,&value);
        return result;
    } catch (...) { return -1; }
}

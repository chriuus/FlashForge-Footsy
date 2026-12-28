// Preview geometry only. The original project stays at its source precision.
// Subdivision convention: OrcaSlicer v2.5.4 TriangleSelector::perform_split
// and ::deserialize. The paint stream visits the children in reverse order.
#include <jni.h>
#include <cmath>
#include <cstdint>
#include <algorithm>
#include <memory>
#include <vector>

namespace {
struct Point { float x, y, z; };
Point mid(Point a, Point b) {
    return {(a.x+b.x)*.5f, (a.y+b.y)*.5f, (a.z+b.z)*.5f};
}
struct Vertex { int16_t x,y,z,id; };
static_assert(sizeof(Vertex)==8);
struct Invalid {};
struct Limit {};
void check(bool valid) { if (!valid) throw Invalid{}; }

// The same limits as ModelArchive.
constexpr int64_t maxPoints=8000000, maxFaces=8000000, maxPaint=32000000, maxTriangles=40000000;

// Draws a shape with fewer triangles than it has. The first point in every cube of a grid stands for all
// points in it, so flat surfaces stay flat and neighbors keep fitting together.
class Clusters {
    struct Slot { uint64_t key; int16_t x,y,z; uint16_t taken; };
    std::vector<Slot> slots;
    const float step;
    size_t used=0;
public:
    Clusters(float cell, int limit) : step(1/cell) {
        size_t n=1024;
        while (n < size_t(limit)*2) n*=2;
        slots.resize(n);
    }
    // The slot number identifies the point.
    size_t put(Point p) {
        const auto part=[&](float v) { return uint64_t(int64_t(std::floor(v*step))+(1<<20)) & 0x1fffff; };
        const uint64_t key=part(p.x)<<42 | part(p.y)<<21 | part(p.z);
        uint64_t hash=key*0x9E3779B97F4A7C15ull;
        for (size_t i=(hash^(hash>>32))&(slots.size()-1);;i=(i+1)&(slots.size()-1)) {
            Slot& s=slots[i];
            if (!s.taken) {
                if (++used > slots.size()*3/4) throw Limit{};
                s={key,int16_t(std::round(p.x*64)),int16_t(std::round(p.y*64)),int16_t(std::round(p.z*64)),1};
                return i;
            }
            if (s.key==key) return i;
        }
    }
    Vertex at(size_t i, int id) const { return {slots[i].x,slots[i].y,slots[i].z,int16_t(id)}; }
};
struct Decoder {
    const jbyte* codes;
    int cursor, start, base, colors, limit, count;
    Vertex* output;
    std::vector<jint>& used;
    Clusters* clusters = nullptr;

    int next() {
        check(cursor > start);
        const int n = codes[--cursor];
        check(n >= 0 && n <= 15);
        return n;
    }
    void leaf(Point a, Point b, Point c, int id) {
        check(id >= 1 && id <= colors);
        // A color counts even when nothing of it is large enough to be drawn.
        used[id] = 1;
        if (clusters) {
            const size_t i=clusters->put(a), j=clusters->put(b), k=clusters->put(c);
            if (i==j || j==k || i==k) return;
            if (count >= limit) throw Limit{};
            for (auto p : {i,j,k}) *output++ = clusters->at(p,id);
            ++count;
            return;
        }
        if (count >= limit) throw Limit{};
        if (output) {
            for (auto p : {a,b,c}) {
                *output++ = {int16_t(std::round(p.x*64)), int16_t(std::round(p.y*64)),
                             int16_t(std::round(p.z*64)), int16_t(id)};
            }
        }
        ++count;
    }
    void triangle(Point a, Point b, Point c, int depth) {
        check(depth <= 24);
        const int op = next(), split = op & 3, side = op >> 2;
        if (!split) {
            int id = side;
            if (side == 3) {
                int ext;
                do { ext = next(); id += ext; check(id <= colors); } while (ext == 15);
            }
            leaf(a,b,c,id ? id : base);
            return;
        }
        check(side <= 2 && (split != 3 || side == 0));
        Point v[] = {a,b,c,a,b};
        a = v[side]; b = v[side+1]; c = v[side+2];
        const auto ab = mid(a,b), bc = mid(b,c), ca = mid(c,a);
        const int d = depth+1;
        if (split == 1) {
            triangle(bc,c,a,d); triangle(a,b,bc,d);
        } else if (split == 2) {
            triangle(b,c,ca,d); triangle(ab,b,ca,d); triangle(a,ab,ca,d);
        } else {
            triangle(ab,bc,ca,d); triangle(bc,c,ca,d);
            triangle(ab,b,bc,d); triangle(a,ab,ca,d);
        }
    }
};
}

// Both passes validate everything they read, because the file can be damaged. No native pointers are kept between calls.
extern "C" JNIEXPORT jint JNICALL
Java_org_footsy_app_Geometry_count(JNIEnv* env, jobject, jobject indices, jobject paint) {
    try {
        const auto fb=env->GetDirectBufferCapacity(indices), np=env->GetDirectBufferCapacity(paint);
        check(fb>0 && fb<=maxFaces*16 && fb%16==0 && np>=0 && np<=maxPaint);
        const auto* faces=static_cast<const jint*>(env->GetDirectBufferAddress(indices));
        const auto* bytes=static_cast<const jbyte*>(env->GetDirectBufferAddress(paint));
        check(faces && (!np || bytes));
        // Every color that the format can name. The real number of colors is checked when the mesh is built.
        std::vector<jint> used(273,0);
        Decoder d{bytes,0,0,1,272,int(maxTriangles),0,nullptr,used};
        int end=0;
        for (int i=0; i<fb/4; i+=4) {
            d.start=end;
            end=faces[i+3];
            check(end>=d.start && end<=np);
            d.cursor=end;
            if (d.start==end) ++d.count;
            else d.triangle({},{},{},0);
            check(d.cursor==d.start);
        }
        check(end==np && d.count<=maxTriangles);
        return d.count;
    } catch (...) { return -1; }
}

extern "C" JNIEXPORT jfloat JNICALL
Java_org_footsy_app_Geometry_area(JNIEnv* env, jobject, jobject xyz, jobject indices) {
    const auto vb=env->GetDirectBufferCapacity(xyz), fb=env->GetDirectBufferCapacity(indices);
    const auto* coords=static_cast<const float*>(env->GetDirectBufferAddress(xyz));
    const auto* faces=static_cast<const jint*>(env->GetDirectBufferAddress(indices));
    if (vb<=0 || vb%12 || fb<=0 || fb%16 || !coords || !faces) return 0;
    double sum=0;
    for (int64_t i=0; i<fb/4; i+=4) {
        const float* p[3];
        for (int k=0; k<3; ++k) {
            const jint at=faces[i+k];
            if (at<0 || at>=vb/12) return 0;
            p[k]=coords+3*int64_t(at);
        }
        const float ax=p[1][0]-p[0][0], ay=p[1][1]-p[0][1], az=p[1][2]-p[0][2];
        const float bx=p[2][0]-p[0][0], by=p[2][1]-p[0][1], bz=p[2][2]-p[0][2];
        const float x=ay*bz-az*by, y=az*bx-ax*bz, z=ax*by-ay*bx;
        sum+=std::sqrt(x*x+y*y+z*z)/2;
    }
    return std::isfinite(sum) ? float(sum) : 0;
}

extern "C" JNIEXPORT jint JNICALL
Java_org_footsy_app_Geometry_expand(JNIEnv* env, jobject, jobject xyz, jobject indices,
                                   jobject paint, jint base, jintArray usage,
                                   jint budget, jfloat cell, jobject destination) {
    try {
        const auto vb=env->GetDirectBufferCapacity(xyz), fb=env->GetDirectBufferCapacity(indices);
        const auto np=env->GetDirectBufferCapacity(paint);
        check(vb>0 && vb<=maxPoints*12 && vb%12==0 && fb>0 && fb<=maxFaces*16 && fb%16==0);
        check(np>=0 && np<=maxPaint);
        const int nv=vb/4, nf=fb/4, nc=env->GetArrayLength(usage);
        check(nc>=2 && nc<=273 && budget>0 && budget<=5000000 && (cell==0 || (cell>=.01f && cell<=64)));
        const auto* coords=static_cast<const float*>(env->GetDirectBufferAddress(xyz));
        const auto* faces=static_cast<const jint*>(env->GetDirectBufferAddress(indices));
        const auto* bytes=static_cast<const jbyte*>(env->GetDirectBufferAddress(paint));
        auto* out=static_cast<Vertex*>(env->GetDirectBufferAddress(destination));
        check(coords && faces && (!np || bytes) && out);
        check(env->GetDirectBufferCapacity(destination)<=int64_t(budget)*24);
        budget=int(env->GetDirectBufferCapacity(destination)/24);
        std::vector<jint> used(nc,0);
        for (int i=0; i<nv; ++i) check(std::isfinite(coords[i]) && std::abs(coords[i])<511);
        auto point=[&](int index) {
            check(index>=0 && index<nv/3);
            return Point{coords[index*3],coords[index*3+1],coords[index*3+2]};
        };
        std::unique_ptr<Clusters> clusters;
        if (cell>0) clusters=std::make_unique<Clusters>(cell,budget);
        Decoder d{bytes,0,0,base,nc-1,budget,0,out,used,clusters.get()};
        int end=0;
        for (int i=0; i<nf; i+=4) {
            auto a=point(faces[i]), b=point(faces[i+1]), c=point(faces[i+2]);
            d.start=end;
            end=faces[i+3];
            check(end>=d.start && end<=np);
            d.cursor=end;
            if (d.start==end) d.leaf(a,b,c,base);
            else d.triangle(a,b,c,0);
            check(d.cursor==d.start);
        }
        check(end==np);
        env->SetIntArrayRegion(usage,0,nc,used.data());
        return d.count;
    } catch (Limit&) { return -2; }
      catch (...) { return -1; }
}

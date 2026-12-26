// Preview geometry only. The original project stays at its source precision.
// Subdivision convention: OrcaSlicer v2.5.4 TriangleSelector::perform_split
// and ::deserialize. The paint stream visits the children in reverse order.
#include <jni.h>
#include <cmath>
#include <cstdint>
#include <algorithm>
#include <vector>

namespace {
struct Point { float x, y, z; };
Point mid(Point a, Point b) {
    return {(a.x+b.x)*.5f, (a.y+b.y)*.5f, (a.z+b.z)*.5f};
}
struct Vertex { int16_t x,y,z,id; };
static_assert(sizeof(Vertex)==8);
struct Invalid {};
void check(bool valid) { if (!valid) throw Invalid{}; }
struct Decoder {
    const std::vector<jbyte>& codes;
    int cursor, start, base, colors, limit, count;
    Vertex* output;
    std::vector<jint>& used;

    int next() {
        check(cursor > start);
        const int n = codes[--cursor];
        check(n >= 0 && n <= 15);
        return n;
    }
    void leaf(Point a, Point b, Point c, int id) {
        check(id >= 1 && id <= colors && count < limit);
        used[id] = 1;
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

// First pass validates and measures the stream. The second pass writes into
// an exactly sized JVM-owned buffer, with no native pointers kept across calls.
extern "C" JNIEXPORT jint JNICALL
Java_org_footsy_app_Geometry_expand(JNIEnv* env, jobject, jfloatArray xyz, jintArray indices,
                                   jbyteArray paint, jint base, jintArray usage,
                                   jint budget, jobject destination) {
    try {
        const int nv=env->GetArrayLength(xyz), nf=env->GetArrayLength(indices);
        const int np=env->GetArrayLength(paint), nc=env->GetArrayLength(usage);
        check(nv%3==0 && nf%4==0 && nc>=2 && nc<=273 && budget>0 && budget<=5000000);
        std::vector<float> coords(nv);
        std::vector<jint> faces(nf), used(nc,0);
        std::vector<jbyte> bytes(np);
        env->GetFloatArrayRegion(xyz,0,nv,coords.data());
        env->GetIntArrayRegion(indices,0,nf,faces.data());
        if (np) env->GetByteArrayRegion(paint,0,np,bytes.data());
        if (env->ExceptionCheck()) return -1;
        for (float x : coords) check(std::isfinite(x) && std::abs(x)<511);
        auto point=[&](int index) {
            check(index>=0 && index<nv/3);
            return Point{coords[index*3],coords[index*3+1],coords[index*3+2]};
        };
        Vertex* out=nullptr;
        if (destination) {
            check(env->GetDirectBufferCapacity(destination)==int64_t(budget)*24);
            out=static_cast<Vertex*>(env->GetDirectBufferAddress(destination));
            check(out);
        }
        Decoder d{bytes,0,0,base,nc-1,budget,0,out,used};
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
    } catch (...) { return -1; }
}

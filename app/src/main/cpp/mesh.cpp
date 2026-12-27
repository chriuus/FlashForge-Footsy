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
struct Limit {};
void check(bool valid) { if (!valid) throw Invalid{}; }
struct Decoder {
    const jbyte* codes;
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
        check(id >= 1 && id <= colors);
        if (count >= limit) throw Limit{};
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
Java_org_footsy_app_Geometry_expand(JNIEnv* env, jobject, jobject xyz, jobject indices,
                                   jobject paint, jint base, jintArray usage,
                                   jint budget, jobject destination) {
    try {
        const auto vb=env->GetDirectBufferCapacity(xyz), fb=env->GetDirectBufferCapacity(indices);
        const auto np=env->GetDirectBufferCapacity(paint);
        check(vb>0 && vb<=3500000*12 && vb%12==0 && fb>0 && fb<=6000000*16 && fb%16==0);
        check(np>=0 && np<=16000000);
        const int nv=vb/4, nf=fb/4, nc=env->GetArrayLength(usage);
        check(nc>=2 && nc<=273 && budget>0 && budget<=5000000);
        const auto* coords=static_cast<const float*>(env->GetDirectBufferAddress(xyz));
        const auto* faces=static_cast<const jint*>(env->GetDirectBufferAddress(indices));
        const auto* bytes=static_cast<const jbyte*>(env->GetDirectBufferAddress(paint));
        check(coords && faces && (!np || bytes));
        std::vector<jint> used(nc,0);
        for (int i=0; i<nv; ++i) check(std::isfinite(coords[i]) && std::abs(coords[i])<511);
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
    } catch (Limit&) { return -2; }
      catch (...) { return -1; }
}

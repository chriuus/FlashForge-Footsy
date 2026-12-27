// Source-built Orca for the test harness and the opt-in in-app slicer.
// No script runner, plugin host or printer interface.
// Based on the slicing sequence in OrcaStudio Android's OrcaEngine.cpp (AGPL-3.0).
#include <jni.h>
#include <atomic>
#include <cstdio>
#include <fstream>
#include <mutex>
#include <stdexcept>
#include <nlohmann/json.hpp>
#include "libslic3r/BuildVolume.hpp"
#include "libslic3r/GCode/GCodeProcessor.hpp"
#include "libslic3r/Model.hpp"
#include "libslic3r/Preset.hpp"
#include "libslic3r/Format/bbs_3mf.hpp"
#include "libslic3r/Print.hpp"
#include "libslic3r/PrintConfig.hpp"
#include "libslic3r/Utils.hpp"

using namespace Slic3r;

struct ImportData {
    PlateDataPtrs plates;
    std::vector<Preset *> presets;
    ~ImportData() {
        release_PlateData_list(plates);
        for (auto *p : presets) delete p;
    }
};

// Only pre-reviewed converter outputs staged by the instrumentation harness.
static int load_project(const std::string &dir, int number, int expected, Model &model, DynamicPrintConfig &config)
{
    ImportData data;
    ConfigSubstitutionContext ctx(ForwardCompatibilitySubstitutionRule::Disable);
    Semver version;
    bool bbl = false, orca = false;
    DynamicPrintConfig source;
    if (!load_bbs_3mf((dir + "/project.3mf").c_str(), &source, &ctx, &model, &data.plates,
                      &data.presets, &bbl, &orca, &version, nullptr,
                      LoadStrategy::LoadModel | LoadStrategy::LoadConfig) ||
        !ctx.substitutions.empty() || !data.presets.empty() || number < 1 ||
        size_t(number) > data.plates.size() || model.objects.empty())
        throw std::runtime_error("Orca could not load the reviewed plate without substitutions");
    if (!model.plates_custom_gcodes.empty())
        throw std::runtime_error("Layer scripts are not allowed");
    config.set_num_extruders(4);
    config.apply(source);
    auto &diameters = config.option<ConfigOptionFloats>("nozzle_diameter")->values;
    auto &mapping = config.option<ConfigOptionInts>("filament_map")->values;
    if (diameters != std::vector<double>(4, 0.4) || expected < 1 || expected > 272 ||
        config.option<ConfigOptionStrings>("filament_type")->values.size() != size_t(expected) ||
        mapping.size() != size_t(expected) ||
        std::any_of(mapping.begin(), mapping.end(), [](int t){ return t < 1 || t > 4; }))
        throw std::runtime_error("Unexpected tool or filament table");
    auto *plate = data.plates[number - 1];
    if (plate->config.has("curr_bed_type"))
        config.set_deserialize_strict("curr_bed_type", plate->config.opt_serialize("curr_bed_type"));
    if (data.plates.size() > 1) {
        // Use the converter's plate grid. Only explicit, unique instance IDs can be selected.
        std::set<size_t> ids, selected;
        for (auto *p : data.plates)
            for (const auto &entry : p->obj_inst_map) {
                const int id = entry.second.second;
                if (id <= 0 || !ids.insert(id).second)
                    throw std::runtime_error("Ambiguous plate instance");
                if (p == plate) selected.insert(id);
            }
        const int columns = int(std::ceil(std::sqrt(double(data.plates.size()))));
        const Vec3d shift(-307.2 * ((number-1) % columns), 307.2 * ((number-1) / columns), 0);
        for (size_t i = model.objects.size(); i-- > 0;) {
            auto *object = model.objects[i];
            for (size_t j = object->instances.size(); j-- > 0;) {
                auto *inst = object->instances[j];
                if (!ids.erase(inst->loaded_id)) throw std::runtime_error("Unknown plate instance");
                if (selected.erase(inst->loaded_id)) inst->set_offset(inst->get_offset() + shift);
                else object->delete_instance(j);
            }
            if (object->instances.empty()) model.delete_object(i);
            else object->invalidate_bounding_box();
        }
        if (!ids.empty() || !selected.empty()) throw std::runtime_error("Missing plate instance");
        for (auto key : {"wipe_tower_x", "wipe_tower_y"}) {
            auto &values = config.option<ConfigOptionFloats>(key)->values;
            const double coordinate = values.at(number-1);
            values.assign(1, coordinate);
        }
    }
    return expected;
}

// One job per process. The app polls progress, so no JNI calls come from Orca's worker threads.
struct Job {
    std::mutex mutex;
    Print *running = nullptr;
    std::string status;
    std::atomic<int> percent{0};
    std::atomic<bool> canceled{false};

    void attach(Print *print) {
        std::lock_guard<std::mutex> lock(mutex);
        running = print;
        if (print && canceled) print->cancel();
    }
    void cancel() {
        std::lock_guard<std::mutex> lock(mutex);
        canceled = true;
        if (running) running->cancel();
    }
};
static Job app_job;

struct Attach {
    Job *job;
    Attach(Job *j, Print *p) : job(j) { if (job) job->attach(p); }
    ~Attach() { if (job) job->attach(nullptr); }
};

// Counts what the written file really commands, independently of the settings.
static nlohmann::json scan(const std::string &path)
{
    std::ifstream in(path);
    std::string line;
    size_t layers = 0, changes = 0, heats = 0;
    std::set<int> tools;
    while (std::getline(in, line)) {
        if (line.rfind(";LAYER_CHANGE", 0) == 0) ++layers;
        else if (line.size() > 1 && line[0] == 'T' && std::isdigit((unsigned char)line[1])) {
            ++changes;
            tools.insert(std::atoi(line.c_str() + 1));
        } else if (line.rfind("M104 ", 0) == 0 || line.rfind("M109 ", 0) == 0) {
            const size_t s = line.find(" S");
            if (s != std::string::npos && std::atof(line.c_str() + s + 2) > 0) ++heats;
        }
    }
    if (!in.eof()) throw std::runtime_error("Could not read the sliced file");
    return {{"layers", layers}, {"tool_commands", changes}, {"tools", tools}, {"heat_commands", heats}};
}

// Orca's own extrusion moves for the layer preview, streamed so the peak memory does not grow.
// Little endian. Header: "FTSYPTH1", layer count, path count. Per layer: first path, path count,
// top Z (float mm), tool bits. Per path (16 bytes): x0 y0 x1 y1 z in 1/256 mm, reserved,
// width and height in 1/100 mm, zero-based row, role.
static size_t write_paths(const std::string &path, const GCodeProcessorResult &result)
{
    struct Layer { uint32_t first = 0, count = 0; float z = 0; uint32_t tools = 0; };
    struct Path { uint16_t x0, y0, x1, y1, z, reserved; uint8_t width, height, row, role; };
    static_assert(sizeof(Layer) == 16 && sizeof(Path) == 16, "packed preview records");
    auto unit = [](float v) { return uint16_t(std::clamp(std::lround(v * 256.f), 0L, 65535L)); };
    auto cent = [](float v) { return uint8_t(std::clamp(std::lround(v * 100.f), 1L, 255L)); };
    auto visit = [&](auto &&use) {
        Vec3f last = Vec3f::Zero();
        for (const auto &move : result.moves) {
            // Seams are markers beside the path. Internal moves split a straight line where the speed changes.
            // Arc fitting is always off here, so skipping them loses no shape.
            if (move.type == EMoveType::Seam || move.internal_only) continue;
            if (move.type == EMoveType::Extrude) {
                const Path p{unit(last.x()), unit(last.y()), unit(move.position.x()), unit(move.position.y()),
                             unit(move.position.z()), 0, cent(move.width), cent(move.height),
                             move.extruder_id, uint8_t(move.extrusion_role)};
                if (p.x0 != p.x1 || p.y0 != p.y1) use(size_t(move.layer_id), p, move.position.z());
            }
            last = move.position;
        }
    };
    std::vector<Layer> layers;
    size_t total = 0;
    bool ordered = true;
    visit([&](size_t layer, const Path &p, float z) {
        if (layer + 1 < layers.size() || layer > 100000 || p.row > 31) { ordered = false; return; }
        while (layers.size() <= layer) { layers.emplace_back(); layers.back().first = uint32_t(total); }
        auto &l = layers.back();
        ++l.count;
        l.z = std::max(l.z, z);
        l.tools |= 1u << p.row;
        ++total;
    });
    if (!ordered || !total || total > 30000000) return 0;
    std::ofstream out(path, std::ios::binary | std::ios::trunc);
    const uint32_t counts[2] = {uint32_t(layers.size()), uint32_t(total)};
    out.write("FTSYPTH1", 8);
    out.write(reinterpret_cast<const char *>(counts), sizeof(counts));
    out.write(reinterpret_cast<const char *>(layers.data()), layers.size() * sizeof(Layer));
    visit([&](size_t, const Path &p, float) { out.write(reinterpret_cast<const char *>(&p), sizeof(p)); });
    out.close();
    if (out) return total;
    std::remove(path.c_str()); // The slice stays usable without a preview.
    return 0;
}

static std::string describe(const std::string &path, const DynamicPrintConfig &config, int rows,
                            const GCodeProcessorResult &result, const std::vector<StringObjectException> &warnings)
{
    nlohmann::json out = scan(path);
    const auto &stats = result.print_statistics;
    out["seconds"] = stats.modes[size_t(PrintEstimatedStatistics::ETimeMode::Normal)].time;
    auto grams = [&](const std::map<size_t, double> &volumes, int i) {
        auto it = volumes.find(size_t(i));
        return it == volumes.end() ? 0. : it->second * config.option<ConfigOptionFloats>("filament_density")->get_at(i) / 1000.;
    };
    out["filaments"] = nlohmann::json::array();
    for (int i = 0; i < rows; ++i) {
        const double total = grams(stats.total_volumes_per_extruder, i);
        if (total > 0)
            out["filaments"].push_back({{"row", i + 1}, {"grams", total},
                {"tower", grams(stats.wipe_tower_volumes_per_extruder, i)},
                {"support", grams(stats.support_volumes_per_extruder, i)}});
    }
    // Purge, skirt, brim and support are not the first model color.
    for (const auto &move : result.moves) {
        const auto role = move.extrusion_role;
        if (move.type == EMoveType::Extrude && role != erNone && (role < erSkirt)) {
            out["first_model_row"] = int(move.extruder_id) + 1;
            break;
        }
    }
    out["outside"] = result.toolpath_outside;
    out["collision"] = bool(result.conflict_result);
    out["warnings"] = nlohmann::json::array();
    for (const auto &w : warnings) out["warnings"].push_back(w.string);
    return out.dump();
}

static std::string slice_job(const std::string &dir, bool reference, int plate, int expected, int instances,
                             Job *job = nullptr)
{
    set_logging_level(1);
    set_resources_dir(dir);
    set_data_dir(dir);
    set_temporary_dir(dir);
    set_var_dir(dir);
    set_local_dir(dir);
    set_sys_shapes_dir(dir);
    set_custom_gcodes_dir(dir);

    DynamicPrintConfig config = DynamicPrintConfig::full_print_config();
    Model model;
    int rows = 1;
    if (plate > 0) {
        rows = load_project(dir, plate, expected, model, config);
    } else if (reference) {
        // Only a developer-staged, trusted, resolved single-material test fixture.
        DynamicPrintConfig overrides;
        ConfigSubstitutionContext ctx(ForwardCompatibilitySubstitutionRule::Disable);
        std::map<std::string, std::string> meta;
        std::string reason;
        if (overrides.load_from_json(dir + "/reference.json", ctx, false, meta, reason) != 0 ||
            !ctx.substitutions.empty())
            throw std::runtime_error("Incompatible test configuration");
        config.set_num_extruders(4);
        config.apply(overrides);
        if (config.option<ConfigOptionFloats>("nozzle_diameter")->values.size() != 4 ||
            config.option<ConfigOptionStrings>("filament_type")->values.size() != 1)
            throw std::runtime_error("Expected a four-head, single-filament reference");
    } else {
        config.set_num_extruders(1);
        config.set_key_value("printable_area", new ConfigOptionPoints{
            Vec2d(0, 0), Vec2d(256, 0), Vec2d(256, 256), Vec2d(0, 256)});
        config.set_deserialize_strict("layer_height", "0.16");
        config.set_deserialize_strict("initial_layer_print_height", "0.2");
        config.set_deserialize_strict("wall_loops", "4");
        config.set_deserialize_strict("before_layer_change_gcode", "G92 E0");
        // The synthetic defaults pair fast process moves with a 1500 mm/s² machine.
        // Keep these moves under the limit. The reference profile stays untouched.
        for (auto key : {"default_acceleration", "inner_wall_acceleration", "outer_wall_acceleration",
                         "bridge_acceleration", "initial_layer_acceleration", "sparse_infill_acceleration",
                         "internal_solid_infill_acceleration", "top_surface_acceleration", "travel_acceleration"})
            config.set_deserialize_strict(key, "1000");
    }
    config.set_key_value("post_process", new ConfigOptionStrings());
    config.normalize_fdm(rows);

    if (!plate) {
        auto *cube = model.add_object("cube.stl", "cube.stl", make_cube(20, 20, 20));
        cube->center_around_origin();
        cube->add_instance()->set_offset(Vec3d(100, 100, 10));
        cube->ensure_on_bed();
    }
    BuildVolume bed(config.option<ConfigOptionPoints>("printable_area")->values,
                    config.opt_float("printable_height"), {}, {});
    size_t count = 0;
    for (auto *o : model.objects) count += o->instances.size();
    if (!count || count != size_t(instances) || model.update_print_volume_state(bed) != count)
        throw std::runtime_error("Missing or misplaced instance");
    auto storage = std::make_unique<Print>();
    Print &print = *storage;
    if (job)
        print.set_status_callback([job](const PrintBase::SlicingStatus &s) {
            if (s.percent < 0) return;
            std::lock_guard<std::mutex> lock(job->mutex);
            job->percent = std::max(job->percent.load(), std::min(s.percent, 100));
            job->status = s.text;
        });
    print.set_machine(Machine::from_bambu_flag(false));
    print.apply(model, config);
    print.set_check_multi_filaments_compatibility(true);
    std::vector<StringObjectException> warnings;
    auto err = print.validate(&warnings);
    if (!err.string.empty())
        throw std::runtime_error(err.string);
    if (print.empty())
        throw std::runtime_error("Empty cube");
    Model::setExtruderParams(config, rows);
    Model::setPrintSpeedTable(config, print.config());
    GCodeProcessorResult result;
    // Attached after apply(), which resets the cancel flag. An earlier request is replayed here.
    Attach attached(job, &print);
    const std::string output = dir + (plate ? "/plate.gcode" : "/cube.gcode");
    try {
        print.process();
        print.export_gcode(output, &result);
    } catch (const SlicingErrors &errors) {
        throw std::runtime_error(print.slicing_errors_message(errors));
    }
    if (job && job->canceled)
        throw CanceledException();
    if (result.moves.empty())
        throw std::runtime_error("No preview moves");
    // The regression harness is strict. The app shows warnings to the user.
    if (!job && !warnings.empty())
        throw std::runtime_error(warnings.front().string);
    if (!job) return {};
    write_paths(dir + "/plate.paths", result);
    return describe(output, config, rows, result, warnings);
}

extern "C" JNIEXPORT void JNICALL
Java_org_footsy_app_OrcaProbe_slice(JNIEnv *env, jobject, jstring folder, jboolean reference,
                                   jint plate, jint rows, jint instances)
{
    const char *path = env->GetStringUTFChars(folder, nullptr);
    if (!path) return;
    try {
        slice_job(path, reference, plate, rows, instances);
    } catch (const std::exception &e) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), e.what());
    } catch (...) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), "Native Orca error");
    }
    env->ReleaseStringUTFChars(folder, path);
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_footsy_app_SliceEngine_run(JNIEnv *env, jobject, jstring folder, jint plate, jint rows, jint instances)
{
    const char *path = env->GetStringUTFChars(folder, nullptr);
    if (!path) return nullptr;
    const std::string dir = path;
    env->ReleaseStringUTFChars(folder, path);
    std::string report;
    try {
        if (plate < 1) throw std::runtime_error("Choose a plate");
        report = slice_job(dir, false, plate, rows, instances, &app_job);
    } catch (const CanceledException &) {
        env->ThrowNew(env->FindClass("java/util/concurrent/CancellationException"), "Slicing canceled");
        return nullptr;
    } catch (const std::exception &e) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), e.what());
        return nullptr;
    } catch (...) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), "Native Orca error");
        return nullptr;
    }
    return env->NewStringUTF(report.c_str());
}

extern "C" JNIEXPORT void JNICALL Java_org_footsy_app_SliceEngine_cancel(JNIEnv *, jobject) { app_job.cancel(); }

extern "C" JNIEXPORT jint JNICALL Java_org_footsy_app_SliceEngine_percent(JNIEnv *, jobject) { return app_job.percent; }

extern "C" JNIEXPORT jstring JNICALL Java_org_footsy_app_SliceEngine_status(JNIEnv *env, jobject)
{
    std::lock_guard<std::mutex> lock(app_job.mutex);
    return env->NewStringUTF(app_job.status.c_str());
}

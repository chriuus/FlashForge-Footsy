// Test-only, source-built Orca. No script runner, plugin host or printer interface.
// Based on the slicing sequence in OrcaStudio Android's OrcaEngine.cpp (AGPL-3.0).
#include <jni.h>
#include <stdexcept>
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

static void slice_job(const std::string &dir, bool reference, int plate, int expected, int instances)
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
    print.process();
    print.export_gcode(dir + (plate ? "/plate.gcode" : "/cube.gcode"), &result);
    if (result.moves.empty())
        throw std::runtime_error("No preview moves");
    if (!warnings.empty())
        throw std::runtime_error(warnings.front().string);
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

// Source-built Orca only. Fixed cube, no project imports, scripts, plugins or printer interface.
// Based on the slicing sequence in OrcaStudio Android's OrcaEngine.cpp (AGPL-3.0).
#include <jni.h>
#include <stdexcept>
#include "libslic3r/BuildVolume.hpp"
#include "libslic3r/GCode/GCodeProcessor.hpp"
#include "libslic3r/Model.hpp"
#include "libslic3r/Print.hpp"
#include "libslic3r/PrintConfig.hpp"
#include "libslic3r/Utils.hpp"

using namespace Slic3r;

static void slice_cube(const std::string &dir, bool reference)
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
    if (reference) {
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
    config.normalize_fdm(1);

    Model model;
    auto *cube = model.add_object("cube.stl", "cube.stl", make_cube(20, 20, 20));
    cube->center_around_origin();
    cube->add_instance()->set_offset(Vec3d(100, 100, 10));
    cube->ensure_on_bed();
    BuildVolume bed(config.option<ConfigOptionPoints>("printable_area")->values,
                    config.opt_float("printable_height"), {}, {});
    if (model.update_print_volume_state(bed) != 1)
        throw std::runtime_error("Invalid cube placement");
    Print print;
    print.set_machine(Machine::from_bambu_flag(false));
    print.apply(model, config);
    print.set_check_multi_filaments_compatibility(true);
    std::vector<StringObjectException> warnings;
    auto err = print.validate(&warnings);
    if (!err.string.empty())
        throw std::runtime_error(err.string);
    if (print.empty())
        throw std::runtime_error("Empty cube");
    Model::setExtruderParams(config, 1);
    Model::setPrintSpeedTable(config, print.config());
    GCodeProcessorResult result;
    print.process();
    print.export_gcode(dir + "/cube.gcode", &result);
    if (result.moves.empty())
        throw std::runtime_error("No preview moves");
    if (!warnings.empty())
        throw std::runtime_error(warnings.front().string);
}

extern "C" JNIEXPORT void JNICALL
Java_org_footsy_app_OrcaProbe_slice(JNIEnv *env, jobject, jstring folder, jboolean reference)
{
    const char *path = env->GetStringUTFChars(folder, nullptr);
    if (!path) return;
    try {
        slice_cube(path, reference);
    } catch (const std::exception &e) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), e.what());
    } catch (...) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), "Native Orca error");
    }
    env->ReleaseStringUTFChars(folder, path);
}

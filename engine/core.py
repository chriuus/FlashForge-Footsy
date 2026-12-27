"""Narrow the pinned OrcaStudio Android build to the offline FFF experiment."""
from pathlib import Path

lib = Path("src-orca/src/libslic3r")
for name in ("GCode.cpp", "Print.cpp", "Model.cpp"):
    source = lib / name
    code = source.read_text().replace('#include "Format/STEP.hpp"', '')
    if name == "Model.cpp":
        start = code.index("Model Model::read_from_step(")
        end = code.index("// BBS: add part plate related logic", start)
        code = code[:start] + code[end:]
        code = code.replace('result = load_svg(input_file.c_str(), &model, message);',
                            'throw Slic3r::RuntimeError("SVG import unavailable");')
    source.write_text(code)

build = lib / "CMakeLists.txt"
code = build.read_text()
for source in ["STEP.cpp", "STEP.hpp", "svg.cpp", "svg.hpp"]:
    code = code.replace("    Format/" + source + "\n", "")
start = code.index("# Find the OCCT")
end = code.index("target_link_libraries(libslic3r\n", start)
code = code[:start] + "find_package(JPEG REQUIRED)\nfind_package(Draco REQUIRED)\n" + code[end:]
build.write_text(code)

port = Path("android/core/CMakeLists.txt")
cmake = port.read_text()
cmake = cmake[:cmake.index("# --- JNI bridge")]
cmake = cmake.replace("set(SLIC3R_CAD ON)", "set(SLIC3R_CAD OFF)")
cmake = cmake.replace(" -O2 -flto=thin", " -O1 -g0").replace(" -flto=thin", "")
port.write_text(cmake + '\ninclude("/overlay/probe.cmake")\n')

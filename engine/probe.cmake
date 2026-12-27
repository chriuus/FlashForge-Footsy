# Cross-compile upstream Orca. No Python runtime, app updater or network bridge.
set_property(GLOBAL PROPERTY JOB_POOLS heavy=2)
set_property(TARGET libslic3r_cgal PROPERTY JOB_POOL_COMPILE heavy)
target_precompile_headers(libslic3r PRIVATE "$<$<COMPILE_LANGUAGE:CXX>:${ORCA_SRC}/src/libslic3r/pchheader.hpp>")
find_package(Python3 REQUIRED COMPONENTS Interpreter)
set(color_src ${ORCA_SRC}/src/slic3r/Utils/ColorSpaceConvert.cpp)
set(color_gen ${CMAKE_CURRENT_BINARY_DIR}/ColorSpaceConvertGenerated.cpp)
add_custom_command(OUTPUT ${color_gen}
    COMMAND ${Python3_EXECUTABLE} ${CMAKE_CURRENT_SOURCE_DIR}/../scripts/extract_color_space.py ${color_src} ${color_gen}
    DEPENDS ${color_src} ${CMAKE_CURRENT_SOURCE_DIR}/../scripts/extract_color_space.py)
add_library(footsy_orca SHARED /overlay/probe.cpp jni/nanosvg_impl.cpp ${color_gen})
target_link_libraries(footsy_orca PRIVATE libslic3r boost_libs log android)
target_link_options(footsy_orca PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
set_target_properties(footsy_orca PROPERTIES CXX_VISIBILITY_PRESET hidden)

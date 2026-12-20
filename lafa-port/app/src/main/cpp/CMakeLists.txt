cmake_minimum_required(VERSION 3.22.1)
project(jiege_native CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# One LSPosed native module (see assets/native_init). native_entry.cpp owns the
# LSPosed entry point and routes library-load callbacks to the feature files.
add_library(jiege_native SHARED
    native_entry.cpp
    capture_dump.cpp
    raw_dump.cpp
    ccm_dump.cpp
    hdrt_dump.cpp
    gr_basictone.cpp
    pop_path_remap.cpp
    natural_mode.cpp
    natural_toning.cpp
    natural_photo_detail.cpp
    decision_cond.cpp
    master_tree_probe.cpp
    crash_trace.cpp
    wide21_probe.cpp
    hasselblad_tags.cpp
    aps_probe.cpp
    unlock25mp.cpp
    soft_light.cpp
    pop_adjust.cpp
    pop_front_uhdr.cpp
    pop_lightflow_capture.cpp
    master_lut_slots.cpp)

target_compile_options(jiege_native PRIVATE -O2 -fvisibility=hidden)
target_link_libraries(jiege_native log dl camera2ndk android EGL GLESv3 jnigraphics)

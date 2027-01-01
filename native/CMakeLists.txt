cmake_minimum_required(VERSION 3.20)
project(rwpp_native VERSION 0.1.0 LANGUAGES C)
set(CMAKE_C_STANDARD 17)
set(CMAKE_C_STANDARD_REQUIRED ON)
set(CMAKE_C_EXTENSIONS OFF)
set(RW_JAVA_HOME "$ENV{JAVA_HOME}" CACHE PATH "JDK home for the JNI bridge")
# Ship only the batch kernels invoked by the client. Simulation belongs to the game.
add_library(rwpp_native SHARED
    src/rw_broadphase.c
    src/rw_broadphase_jni.c
    src/rw_snapshot_jni.c
    src/rw_flow_jni.c
)
# Keep the filename used by existing clients and launchers.
set_target_properties(rwpp_native PROPERTIES OUTPUT_NAME "rwpp-base-engine")
if(NOT EXISTS "${RW_JAVA_HOME}/include/jni.h")
    message(FATAL_ERROR "Set RW_JAVA_HOME or JAVA_HOME to a JDK containing include/jni.h")
endif()
if(WIN32)
    set(jni_platform win32)
elseif(APPLE)
    set(jni_platform darwin)
else()
    set(jni_platform linux)
endif()
target_include_directories(rwpp_native PRIVATE "${RW_JAVA_HOME}/include" "${RW_JAVA_HOME}/include/${jni_platform}")
target_compile_definitions(rwpp_native PRIVATE RW_BUILD_SHARED)
if(WIN32)
    set_target_properties(rwpp_native PROPERTIES PREFIX "")
endif()
if(MSVC)
    set_property(TARGET rwpp_native PROPERTY INTERPROCEDURAL_OPTIMIZATION_RELEASE TRUE)
    target_compile_options(rwpp_native PRIVATE /W4 /WX /fp:strict /utf-8)
else()
    target_compile_options(rwpp_native PRIVATE -Wall -Wextra -Werror -Wpedantic -fno-fast-math -ffp-contract=off -fexcess-precision=standard -fvisibility=hidden)
    target_link_libraries(rwpp_native PRIVATE m)
endif()

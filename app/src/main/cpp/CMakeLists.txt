# Native part of the app: the melonDS core (git submodule in external/melonDS)
# plus our own Android frontend glue.
cmake_minimum_required(VERSION 3.22)
project(ndsemu C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(MELONDS_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../external/melonDS")
if (NOT EXISTS "${MELONDS_DIR}/src/NDS.cpp")
    message(FATAL_ERROR "melonDS sources not found. Run: git submodule update --init --recursive")
endif()

# Only the emulator core: no Qt/SDL desktop frontend, no OpenGL renderer yet
# (the software renderer is used), no GDB stub.
set(BUILD_QT_SDL OFF CACHE BOOL "" FORCE)
set(ENABLE_OGLRENDERER OFF CACHE BOOL "" FORCE)
set(ENABLE_GDBSTUB OFF CACHE BOOL "" FORCE)
# Link-time optimisation (melonDS's own default) for the phone build: a
# faster emulator core. Off for the desktop test build.
if (ANDROID)
    set(ENABLE_LTO_RELEASE ON CACHE BOOL "" FORCE)
    set(CMAKE_INTERPROCEDURAL_OPTIMIZATION_RELEASE TRUE)
else()
    set(ENABLE_LTO_RELEASE OFF CACHE BOOL "" FORCE)
endif()
# JIT recompiler: melonDS supports arm64 and x86_64. It can be turned off at
# runtime from the app settings.
add_subdirectory("${MELONDS_DIR}" melonDS EXCLUDE_FROM_ALL)

add_library(ndsemu_core STATIC
    core/EmulatorCore.cpp
    core/Platform_Android.cpp
    core/RelayBackend.cpp
    core/SkipRenderer.cpp)
set_target_properties(ndsemu_core PROPERTIES POSITION_INDEPENDENT_CODE ON)
target_include_directories(ndsemu_core PUBLIC core)
target_link_libraries(ndsemu_core PUBLIC core)

if (ANDROID)
    add_library(ndsemu SHARED jni/NativeBridge.cpp)
    find_library(log-lib log)
    target_link_libraries(ndsemu PRIVATE ndsemu_core ${log-lib})
    target_link_options(ndsemu PRIVATE "-Wl,-z,max-page-size=16384")
else()
    # Desktop build, used by CI and developers to check the native code
    # without an Android device.
    find_package(JNI)
    if (JNI_FOUND)
        add_library(ndsemu SHARED jni/NativeBridge.cpp)
        target_include_directories(ndsemu PRIVATE ${JNI_INCLUDE_DIRS})
        target_link_libraries(ndsemu PRIVATE ndsemu_core)
    endif()
    add_executable(ndsemu_smoketest tests/SmokeTest.cpp)
    target_link_libraries(ndsemu_smoketest PRIVATE ndsemu_core)
    add_executable(ndsemu_relaytest tests/RelayTest.cpp)
    target_link_libraries(ndsemu_relaytest PRIVATE ndsemu_core)
endif()

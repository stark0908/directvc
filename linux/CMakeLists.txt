# The Linux app: Qt Quick window, shared logic from ../core, calls from engine/.
cmake_minimum_required(VERSION 3.21)
project(reminder VERSION 2.2.0 LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_AUTOMOC ON)
if(NOT CMAKE_BUILD_TYPE)
    set(CMAKE_BUILD_TYPE Release)
endif()

find_package(Qt6 6.5 REQUIRED COMPONENTS Quick WebSockets DBus)
find_package(OpenSSL REQUIRED)
find_package(PkgConfig REQUIRED)
pkg_check_modules(SECRET REQUIRED IMPORTED_TARGET libsecret-1)
pkg_check_modules(CHIP REQUIRED IMPORTED_TARGET libva libva-drm libavcodec libavutil)

# The shared logic. Gradle itself decides what is out of date.
set(CORE ${CMAKE_SOURCE_DIR}/../core)
if(CMAKE_BUILD_TYPE STREQUAL "Debug")
    set(CORE_KIND Debug)
    set(CORE_LIB ${CORE}/build/bin/linuxX64/debugStatic/libcore.a)
else()
    set(CORE_KIND Release)
    set(CORE_LIB ${CORE}/build/bin/linuxX64/releaseStatic/libcore.a)
endif()
add_custom_target(core_library
    COMMAND ./gradlew --console=plain -q :core:link${CORE_KIND}StaticLinuxX64
    WORKING_DIRECTORY ${CMAKE_SOURCE_DIR}/..
    BYPRODUCTS ${CORE_LIB}
    COMMENT "Building the shared logic" USES_TERMINAL)

# The call engine (WebRTC), made by engine/build.sh.
set(ENGINE_LIB ${CMAKE_SOURCE_DIR}/engine/libreminder-engine.so)
if(NOT EXISTS ${ENGINE_LIB})
    message(FATAL_ERROR "Run engine/build.sh first; it makes ${ENGINE_LIB}")
endif()
add_library(engine SHARED IMPORTED)
set_target_properties(engine PROPERTIES IMPORTED_LOCATION ${ENGINE_LIB} INTERFACE_INCLUDE_DIRECTORIES "${CMAKE_SOURCE_DIR}/engine;${CORE}/src/linuxX64Main/c")

add_library(video_chip STATIC src/video_chip.h src/video_encoder.cpp src/video_decoder.cpp)
target_include_directories(video_chip PUBLIC src engine)
target_compile_options(video_chip PRIVATE -Wall -Wextra -O2)
target_link_libraries(video_chip PUBLIC PkgConfig::CHIP)

qt_add_executable(reminder
    src/main.cpp
    src/core.cpp src/core.h
    src/server_sockets.cpp src/server_sockets.h
    src/keyring.cpp src/keyring.h
    src/video_feed.cpp src/video_feed.h
    ${CORE}/src/linuxX64Main/c/crypto.c)
add_dependencies(reminder core_library)
target_include_directories(reminder PRIVATE ${CORE}/src/linuxX64Main/c)
target_compile_options(reminder PRIVATE -Wall -Wextra)
target_compile_definitions(reminder PRIVATE APP_VERSION="${PROJECT_VERSION}" QT_NO_CAST_FROM_ASCII
    $<$<CONFIG:Debug>:DIRECTVC_TEST>)
target_link_libraries(reminder PRIVATE ${CORE_LIB} engine video_chip Qt6::Quick Qt6::WebSockets Qt6::DBus OpenSSL::Crypto PkgConfig::SECRET resolv dl pthread)
target_link_options(reminder PRIVATE -Wl,--gc-sections)

if(CMAKE_BUILD_TYPE STREQUAL "Debug")
    enable_testing()
    add_executable(video_chip_test test/video_chip_test.cpp)
    target_link_libraries(video_chip_test PRIVATE video_chip)
    add_test(NAME video_chip COMMAND video_chip_test)
    add_test(NAME two_laptops COMMAND python3 ${CMAKE_SOURCE_DIR}/test/two_laptops.py ${CMAKE_BINARY_DIR})
endif()

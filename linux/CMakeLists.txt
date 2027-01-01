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

qt_add_executable(reminder
    src/main.cpp
    src/core.cpp src/core.h
    src/server_sockets.cpp src/server_sockets.h
    src/keyring.cpp src/keyring.h
    ${CORE}/src/linuxX64Main/c/crypto.c)
add_dependencies(reminder core_library)
target_include_directories(reminder PRIVATE ${CORE}/src/linuxX64Main/c)
target_compile_options(reminder PRIVATE -Wall -Wextra)
target_compile_definitions(reminder PRIVATE APP_VERSION="${PROJECT_VERSION}" QT_NO_CAST_FROM_ASCII
    $<$<CONFIG:Debug>:DIRECTVC_TEST>)
target_link_libraries(reminder PRIVATE ${CORE_LIB} Qt6::Quick Qt6::WebSockets Qt6::DBus OpenSSL::Crypto PkgConfig::SECRET resolv dl pthread)
target_link_options(reminder PRIVATE -Wl,--gc-sections)

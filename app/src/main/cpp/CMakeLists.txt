cmake_minimum_required(VERSION 3.22.1)
project(psquickjs LANGUAGES C)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_EXTENSIONS ON)
set(CMAKE_C_VISIBILITY_PRESET hidden)

add_library(psquickjs SHARED
    quickjs_jni.c
    quickjs-ng/quickjs.c
    quickjs-ng/dtoa.c
    quickjs-ng/libregexp.c
    quickjs-ng/libunicode.c
)

target_include_directories(psquickjs PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/quickjs-ng)
target_compile_definitions(psquickjs PRIVATE _GNU_SOURCE QUICKJS_NG_BUILD)
target_compile_options(psquickjs PRIVATE
    -Os
    -funsigned-char
    -Wno-sign-compare
    -Wno-unused-parameter
    -Wno-implicit-fallthrough
    -Wno-missing-field-initializers
)
target_link_libraries(psquickjs m log)

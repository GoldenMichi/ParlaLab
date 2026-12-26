cmake_minimum_required(VERSION 3.22)
project(parlaphone C)

set(PS ${CMAKE_CURRENT_SOURCE_DIR}/pocketsphinx)
file(GLOB_RECURSE PS_SOURCES ${PS}/src/*.c)

# Solo se exportan las funciones JNI.
add_library(parlaphone SHARED jni.c phonetic.c ${PS_SOURCES})
target_include_directories(parlaphone PRIVATE config ${PS}/include ${PS}/src)
target_compile_definitions(parlaphone PRIVATE HAVE_CONFIG_H)
target_compile_options(parlaphone PRIVATE -O2 -fvisibility=hidden -w)
target_link_options(parlaphone PRIVATE -Wl,-z,max-page-size=16384)
target_link_libraries(parlaphone PRIVATE m)
if (ANDROID)
    # PocketSphinx escribe sus avisos en el registro del sistema
    target_link_libraries(parlaphone PRIVATE log)
endif ()

cmake_minimum_required(VERSION 3.22)
project(parlalab C CXX)

# ---- Evaluación fonética (PocketSphinx) ----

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

# ---- Reconocimiento de voz (Whisper) ----
# Se compila dos veces: una versión que funciona en cualquier procesador de 64 bits
# y otra que aprovecha los modernos. NativeWhisper.kt elige al abrir la app.

set(WH ${CMAKE_CURRENT_SOURCE_DIR}/whisper)
set(CPU ${WH}/ggml/src/ggml-cpu)
set(WHISPER_SOURCES
    whisper_engine.cpp ${WH}/src/whisper.cpp ${WH}/src/aneforge/whisper-aneforge.cpp
    ${WH}/ggml/src/ggml.c ${WH}/ggml/src/ggml.cpp ${WH}/ggml/src/ggml-alloc.c ${WH}/ggml/src/ggml-backend.cpp
    ${WH}/ggml/src/ggml-backend-meta.cpp ${WH}/ggml/src/ggml-backend-reg.cpp ${WH}/ggml/src/ggml-backend-dl.cpp
    ${WH}/ggml/src/ggml-opt.cpp ${WH}/ggml/src/ggml-threading.cpp ${WH}/ggml/src/ggml-quants.c ${WH}/ggml/src/gguf.cpp
    ${CPU}/ggml-cpu.c ${CPU}/ggml-cpu.cpp ${CPU}/repack.cpp ${CPU}/hbm.cpp ${CPU}/quants.c ${CPU}/traits.cpp
    ${CPU}/amx/amx.cpp ${CPU}/amx/mmq.cpp ${CPU}/tiled/tiled.cpp ${CPU}/tiled/tiled-kernel.cpp
    ${CPU}/binary-ops.cpp ${CPU}/unary-ops.cpp ${CPU}/vec.cpp ${CPU}/ops.cpp ${CPU}/llamafile/sgemm.cpp)

function(add_whisper name arch)
    add_library(${name} SHARED ${WHISPER_SOURCES} ${CPU}/arch/${arch}/quants.c ${CPU}/arch/${arch}/repack.cpp)
    target_compile_features(${name} PRIVATE cxx_std_17 c_std_11)
    target_include_directories(${name} PRIVATE . config/whisper ${WH}/include ${WH}/src ${WH}/ggml/include ${WH}/ggml/src ${CPU})
    target_compile_definitions(${name} PRIVATE _GNU_SOURCE NDEBUG WHISPER_VERSION="1.9" GGML_USE_CPU GGML_USE_CPU_REPACK GGML_USE_LLAMAFILE GGML_SCHED_MAX_COPIES=4)
    target_compile_options(${name} PRIVATE -O3 -ffunction-sections -fdata-sections -w ${ARGN})
    if (ANDROID)
        target_compile_options(${name} PRIVATE -fvisibility=hidden)
    endif ()
    target_link_options(${name} PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384)
    if (ANDROID)
        target_sources(${name} PRIVATE whisper_jni.cpp)
        target_link_libraries(${name} PRIVATE android log)
    endif ()
endfunction()

if (ANDROID_ABI STREQUAL "arm64-v8a")
    add_whisper(whisper_base arm)
    add_whisper(whisper_fast arm -march=armv8.2-a+fp16+dotprod)
elseif (ANDROID_ABI STREQUAL "x86_64" OR NOT ANDROID)
    add_whisper(whisper_base x86 -msse4.2)
    add_whisper(whisper_fast x86 -mavx2 -mfma -mf16c -mbmi2)
endif ()
if (NOT ANDROID)
    # En el ordenador: prueba del reconocimiento con grabaciones
    add_executable(whisper_test EXCLUDE_FROM_ALL whisper_test.cpp)
    target_compile_features(whisper_test PRIVATE cxx_std_17)
    target_include_directories(whisper_test PRIVATE ${WH}/include ${WH}/ggml/include)
    target_link_libraries(whisper_test PRIVATE whisper_fast)
endif ()

# ---- Conversación con la IA (llama.cpp) ----
if (ANDROID_ABI STREQUAL "arm64-v8a" OR ANDROID_ABI STREQUAL "x86_64" OR NOT ANDROID)
    # Gradle compila el APK de depuración con -O0, y así la IA va unas 20 veces más lenta.
    # Esta opción se añade después de la de Gradle, y gana la última.
    add_compile_options(-O3 -DNDEBUG)
    # Los teléfonos nuevos usan páginas de memoria de 16 KB
    if (ANDROID)
        add_link_options(-Wl,-z,max-page-size=16384)
    endif ()
    add_subdirectory(llama)
    if (ANDROID)
        add_library(parlachat SHARED chat_engine.cpp chat_jni.cpp)
        target_compile_features(parlachat PRIVATE cxx_std_17)
        target_link_libraries(parlachat PRIVATE llama)
    else ()
        # En el ordenador: prueba del motor con un modelo real
        add_executable(chat_test chat_test.cpp chat_engine.cpp)
        target_compile_features(chat_test PRIVATE cxx_std_17)
        target_link_libraries(chat_test PRIVATE llama)
    endif ()
endif ()

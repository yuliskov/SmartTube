cmake_minimum_required(VERSION 3.22)
project(hmsep C)
# libonnxruntime.so and the ort/ headers are fetched by scripts/fetch-voice-only.sh
add_library(onnxruntime SHARED IMPORTED)
set_target_properties(onnxruntime PROPERTIES IMPORTED_LOCATION ${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}/libonnxruntime.so)
add_library(hmsep SHARED hm_sep.c hm_vocals.c)
target_compile_options(hmsep PRIVATE -O3 -ffast-math -Wall)
target_link_libraries(hmsep onnxruntime log m)

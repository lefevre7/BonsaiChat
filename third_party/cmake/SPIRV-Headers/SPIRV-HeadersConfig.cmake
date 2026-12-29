# Minimal package config so llama.cpp's Vulkan build finds SPIR-V headers.
# Points at the copy that ships inside the Android NDK (no download needed).
if(DEFINED ENV{ANDROID_NDK})
  set(_ndk "$ENV{ANDROID_NDK}")  # tools/build_llama.sh sets it
else()
  set(_ndk "$ENV{HOME}/Library/Android/sdk/ndk/28.2.13676358")
endif()
set(SPIRV-Headers_INCLUDE_DIR "${_ndk}/sources/third_party/shaderc/third_party/spirv-tools/external/spirv-headers/include")
if(NOT TARGET SPIRV-Headers::SPIRV-Headers)
  add_library(SPIRV-Headers::SPIRV-Headers INTERFACE IMPORTED)
  set_target_properties(SPIRV-Headers::SPIRV-Headers PROPERTIES INTERFACE_INCLUDE_DIRECTORIES "${SPIRV-Headers_INCLUDE_DIR}")
endif()
set(SPIRV-Headers_FOUND TRUE)

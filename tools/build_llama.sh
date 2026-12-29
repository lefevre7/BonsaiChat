#!/bin/zsh
# Builds PrismML's llama.cpp fork (release prism-b12397-30256a2) for the Mac and for Android.
# Runs on a Mac (zsh, the NDK's darwin-x86_64 tools). The Android NDK is r28c (28.2.13676358):
# set ANDROID_NDK to its folder if it isn't ~/Library/Android/sdk/ndk/28.2.13676358.
# Sources live in third_party/ (downloaded once, owner-approved 2026-12-28; not in git; README.md says how):
#   third_party/downloads/llama.cpp-prism-b12397-30256a2.tar.gz  sha256 f6931b755fa70a0510266bcf0b3c714636b40ab2f12254d992c93bc1f0b9ac65
#   third_party/downloads/Vulkan-Headers-vulkan-sdk-1.4.370.0.tar.gz sha256 e5c30210ffe513138552c12f5e3cc98224c9982df6ed93a4b7c76e7a8524ac1e
# Nothing here downloads: the web UI, KleidiAI, OpenMP and SSL fetches are all off.
# The SPIR-V headers come from the NDK (third_party/cmake/SPIRV-Headers points there).
#
#   tools/build_llama.sh mac       # Metal build for the quality tests: build-mac/bin
#   tools/build_llama.sh android   # arm64, every CPU version + Vulkan: build-android/bin
#   tools/build_llama.sh strip     # stripped Android libraries and tools: build-out/android-arm64
#   tools/build_llama.sh jni       # the app's engine library, and all app libraries into app/src/main/jniLibs
#   tools/build_llama.sh mac-test  # the engine's check on the Mac CPU
set -euo pipefail
ROOT=${0:A:h:h}
L=$ROOT/third_party/llama.cpp
N=${ANDROID_NDK:-$HOME/Library/Android/sdk/ndk/28.2.13676358}
export ANDROID_NDK=$N  # third_party/cmake/SPIRV-Headers reads it too
COMMON=(-DCMAKE_BUILD_TYPE=Release -DLLAMA_OPENSSL=OFF -DLLAMA_USE_PREBUILT_UI=OFF -DLLAMA_BUILD_UI=OFF
        -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF -DGGML_OPENMP=OFF)

case ${1:-} in
  mac)
    cmake -S $L -B $L/build-mac $COMMON
    cmake --build $L/build-mac -j $(sysctl -n hw.ncpu) --target llama-cli llama-completion llama-bench \
      llama-mtmd-cli llama-kv-mean-center llama-server llama-perplexity
    ;;
  android)
    SP=$N/sources/third_party/shaderc/third_party/spirv-tools/external/spirv-headers/include
    cmake -S $L -B $L/build-android $COMMON \
      -DCMAKE_TOOLCHAIN_FILE=$N/build/cmake/android.toolchain.cmake -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-31 \
      -DBUILD_SHARED_LIBS=ON -DGGML_BACKEND_DL=ON -DGGML_CPU_ALL_VARIANTS=ON -DGGML_NATIVE=OFF -DGGML_LLAMAFILE=OFF \
      -DLLAMA_BUILD_SERVER=ON \
      -DGGML_VULKAN=ON -DVulkan_INCLUDE_DIR=$ROOT/third_party/Vulkan-Headers/include \
      -DVulkan_GLSLC_EXECUTABLE=$N/shader-tools/darwin-x86_64/glslc \
      -DVulkan_LIBRARY=$N/toolchains/llvm/prebuilt/darwin-x86_64/sysroot/usr/lib/aarch64-linux-android/31/libvulkan.so \
      -DSPIRV-Headers_DIR=$ROOT/third_party/cmake/SPIRV-Headers "-DCMAKE_CXX_FLAGS=-isystem $SP"
    cmake --build $L/build-android -j $(sysctl -n hw.ncpu) --target llama-bench llama-server
    ;;
  strip)
    S=$ROOT/build-out/android-arm64
    mkdir -p $S
    cd $L/build-android/bin
    for f in lib*.so llama-bench llama-server; do
      $N/toolchains/llvm/prebuilt/darwin-x86_64/bin/llvm-strip --strip-unneeded -o $S/$f $f
    done
    ls -la $S
    ;;
  jni)
    # The app's engine (native/engine.cpp + jni.cpp) over the stripped llama.cpp libraries,
    # then everything the app ships (CPU versions only: no Vulkan, owner's answer 33A).
    S=$ROOT/build-out/android-arm64
    B=$N/toolchains/llvm/prebuilt/darwin-x86_64/bin
    $B/aarch64-linux-android31-clang++ -std=c++17 -O2 -fPIC -shared -Wall -static-libstdc++ \
      -I$L/include -I$L/ggml/include -I$L/tools/mtmd $ROOT/native/engine.cpp $ROOT/native/jni.cpp \
      -L$S -lllama -lmtmd -lggml -lggml-base -llog -Wl,-z,max-page-size=16384 -Wl,--no-undefined \
      -o $ROOT/build-out/libbonsai_jni.so
    $B/llvm-strip --strip-unneeded $ROOT/build-out/libbonsai_jni.so
    J=$ROOT/app/src/main/jniLibs/arm64-v8a
    mkdir -p $J
    cp $S/libggml-base.so $S/libggml.so $S/libggml-cpu-android_*.so $S/libllama.so $S/libmtmd.so $ROOT/build-out/libbonsai_jni.so $J/
    ls -la $J
    ;;
  mac-test)
    # The engine's Mac check on the CPU. Needs the 2B's two files in models/Ternary-Bonsai-2-2B-gguf/
    # and the Mac build (mac). The test photo is bench/assets/test-photo.png as raw RGB (ffmpeg makes it).
    mkdir -p $ROOT/build-out/engine-test
    P=$ROOT/build-out/engine-test/test-photo-1280x960.rgb
    [[ -f $P ]] || ffmpeg -loglevel error -i $ROOT/bench/assets/test-photo.png -f rawvideo -pix_fmt rgb24 $P
    clang++ -std=c++17 -O2 -Wall -I$L/include -I$L/ggml/include -I$L/tools/mtmd $ROOT/native/engine.cpp $ROOT/native/engine_test.cpp \
      -L$L/build-mac/bin -lllama -lmtmd -lggml -lggml-base -Wl,-rpath,$L/build-mac/bin -o $ROOT/build-out/engine-test/engine_test
    M=$ROOT/models/Ternary-Bonsai-2-2B-gguf
    $ROOT/build-out/engine-test/engine_test $M/Ternary-Bonsai-2-2B-PQ2_0.gguf $M/Ternary-Bonsai-2-2B-mmproj-Q8_0.gguf \
      $ROOT/build-out/engine-test/test-photo-1280x960.rgb $ROOT/build-out/engine-test 2> $ROOT/build-out/engine-test/stderr.log
    ;;
  *)
    echo "usage: $0 mac|android|strip|jni|mac-test" >&2
    exit 1
    ;;
esac

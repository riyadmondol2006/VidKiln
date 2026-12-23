#!/bin/bash
# Host build of the native DSP, motion, beat and GIF code with sanity checks.
cd "$(dirname "$0")/.." && mkdir -p build/host && N=app/src/main/cpp
for f in $N/third_party/rnnoise/*.c; do gcc -O3 -w -c "$f" -o build/host/$(basename "$f" .c).o & done
for f in dsp motion gif; do g++ -std=c++17 -O3 -ffast-math -fno-finite-math-only -I$N -I$N/third_party/rnnoise -c $N/$f.cpp -o build/host/$f.o & done; wait
g++ -std=c++17 -O2 -I$N tools/native_test.cpp build/host/{celt_lpc,denoise,kiss_fft,pitch,rnn,rnn_data,dsp,motion,gif}.o -o build/host/native_test && build/host/native_test
g++ -std=c++17 -O1 -D_GLIBCXX_ASSERTIONS -ftrapv -I$N -I$N/third_party/rnnoise -I$N/third_party/signalsmith tools/native_fuzz.cpp $N/dsp.cpp $N/motion.cpp $N/gif.cpp build/host/{celt_lpc,denoise,kiss_fft,pitch,rnn,rnn_data}.o -o build/host/native_fuzz && build/host/native_fuzz

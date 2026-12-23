#!/bin/sh
# Compiles every dumped shader with the NDK's glslc. Run the ShaderDump unit test first.
G=$(ls -d "${ANDROID_HOME:-$HOME/Android/Sdk}"/ndk/*/shader-tools/linux-x86_64/glslc | head -1)
cd "$(dirname "$0")/../app/build/shaders" || exit 1
# glslc only accepts ES 3.10 for SPIR-V, so compile a copy with the version line raised.
rm -rf ../shaders310 && mkdir ../shaders310 && for f in *; do sed '1s/300 es/310 es/' "$f" > "../shaders310/$f"; done; cd ../shaders310
ls | xargs -P 8 -I{} sh -c "$G --target-env=opengl -fauto-map-locations -fauto-bind-uniforms -o /dev/null '{}' 2>&1" | grep -v 'generated' | head -${1:-60}
echo "checked $(ls | wc -l) shaders"

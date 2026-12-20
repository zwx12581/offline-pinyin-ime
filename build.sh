#!/bin/bash
set -e
cd "$(dirname "$0")"
export JAVA_HOME=$PWD/tools/jdk17; export PATH=$JAVA_HOME/bin:$PATH
BT=$PWD/tools/sdk/build-tools/34.0.0
AJ=$PWD/tools/sdk/platforms/android-34/android.jar
rm -rf build && mkdir -p build/classes build/dex
# v2.7.35: embed a build manifest (version+package+
# asset hashes) so a release asset can be proven to be the edition
# it claims; scripts/verify_release.sh asserts standard != rimeice.
{ grep -o 'package="[^"]*"' AndroidManifest.xml; grep -o 'versionName="[^"]*"' AndroidManifest.xml;
  (cd app/assets && sha256sum lexicon.tsv.gz bigram.tsv.gz english.txt 2>/dev/null); } > app/assets/build-manifest.txt
# resources
$BT/aapt2 compile --dir res -o build/res.zip
$BT/aapt2 link -o build/app-unsigned.apk -I $AJ --manifest AndroidManifest.xml \
  -A app/assets --min-sdk-version 26 --target-sdk-version 34 build/res.zip
# compile java (app + sherpa api jar)
find src -name '*.java' > build/sources.txt
$JAVA_HOME/bin/javac -encoding UTF-8 -source 17 -target 17 -cp $AJ:data/sherpa.jar -d build/classes @build/sources.txt
# dex
$BT/d8 --lib $AJ --output build/dex build/classes/com/zwx/ime/*.class data/sherpa.jar
cd build/dex && zip -q ../app-unsigned.apk classes.dex && cd ../..
# Rust native candidate engine (arm64)
export PATH=$HOME/.cargo/bin:$PATH
NDK=$PWD/tools/sdk/ndk/26.3.11579264
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android26-clang
export CC_aarch64_linux_android=$CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER
(cd rust-engine && cargo build --release --target aarch64-linux-android)
cp rust-engine/target/aarch64-linux-android/release/libime_engine.so app/lib/arm64-v8a/
# native libs (arm64 only)
mkdir -p build/lib/arm64-v8a && cp app/lib/arm64-v8a/*.so build/lib/arm64-v8a/
cd build && zip -q -0 app-unsigned.apk lib/arm64-v8a/*.so && cd ..
# align + sign
$BT/zipalign -f -p 4 build/app-unsigned.apk build/app-aligned.apk
if [ ! -f keystore.jks ]; then
  $JAVA_HOME/bin/keytool -genkeypair -keystore keystore.jks -alias ime -keyalg RSA -keysize 2048 \
    -validity 10000 -storepass android -keypass android -dname "CN=Offline IME"
fi
mkdir -p ~/workspace/your_files
$BT/apksigner sign --ks keystore.jks --ks-pass pass:android --key-pass pass:android \
  --out ~/workspace/your_files/offline-pinyin-ime-rust.apk build/app-aligned.apk
rm -f app/assets/build-manifest.txt
ls -lh ~/workspace/your_files/offline-pinyin-ime-rust.apk
$BT/aapt2 dump badging ~/workspace/your_files/offline-pinyin-ime-rust.apk | head -5
$BT/aapt2 dump permissions ~/workspace/your_files/offline-pinyin-ime-rust.apk

# compiles the drawing part (Java) to the format Android runs, native/src/bg.dex
set -e; cd "$(dirname "$0")"; SDK="${ANDROID_HOME:?set it to your Android SDK folder}"; rm -rf out; mkdir out
"$JAVA_HOME/bin/javac" -nowarn -source 11 -target 11 -cp "$SDK/platforms/android-37.0/android.jar" -d out sb/Bg.java
"$JAVA_HOME/bin/java" -cp "$SDK/build-tools/36.0.0/lib/d8.jar" com.android.tools.r8.D8 --release --min-api 28 --lib "$SDK/platforms/android-37.0/android.jar" --output out out/sb/*.class
mv out/classes.dex ../src/bg.dex; rm -rf out; ls -la ../src/bg.dex

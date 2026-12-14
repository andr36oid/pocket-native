#!/bin/bash
# run.sh <scratch-directory> [gradle executable]
# Set ANDROID_SDK_ROOT. Running the Robolectric tests also needs Gradle 8.14.
set -euo pipefail

scratch=$(realpath "${1:?scratch directory}")
android=$(cd "$(dirname "$0")/.." && pwd)
jar="${ANDROID_SDK_ROOT:?Android SDK directory}/platforms/android-34/android.jar"
work=$(mktemp -d "$scratch/pocket-native-tests.XXXXXX")
mkdir "$work/classes"
export JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:+$JAVA_TOOL_OPTIONS }-Djava.io.tmpdir=$work"
mapfile -t sources < <(find "$android/java" -name '*.java')
# andr36oid 2026-12-13: the consoles run Android 11, so the app may use only what Android 11's java.* and
# android.* have (Files.readString crashed the game provider). Compiled against that android.jar as the boot
# class path; ANDROID11_JAR names it, the andr36oid tree's copy by default.
android11="${ANDROID11_JAR:-/andr36oid/src/prebuilts/sdk/30/public/android.jar}"
if [[ -f $android11 ]]; then
    mkdir -p "$work/android11" "$work/lambda/java/lang/invoke" "$work/lambda-classes"
    # Android turns lambdas into classes when it builds; javac needs the JVM's factory, which the stubs lack
    cat > "$work/lambda/java/lang/invoke/LambdaMetafactory.java" <<'STUB'
package java.lang.invoke;
public final class LambdaMetafactory {
    public static CallSite metafactory(MethodHandles.Lookup c, String n, MethodType t, MethodType s, MethodHandle i, MethodType d) { return null; }
    public static CallSite altMetafactory(MethodHandles.Lookup c, String n, MethodType t, Object... a) { return null; }
}
STUB
    javac -source 8 -target 8 -Xlint:-options -bootclasspath "$android11" -d "$work/lambda-classes" "$work/lambda/java/lang/invoke/LambdaMetafactory.java"
    javac -source 8 -target 8 -Xlint:-options -bootclasspath "$android11:$work/lambda-classes" -d "$work/android11" "${sources[@]}"
    printf '%s\n' 'Compiles against Android 11.'
fi
javac --release 11 -cp "$jar" -d "$work/classes" "${sources[@]}" \
    "$android/tests/BuildQueueTest.java" "$android/tests/HomebrewTest.java" "$android/tests/ConsoleBuilderTest.java" "$android/tests/TruncationProof.java" "$android/tests/BuildTimingTest.java" "$android/tests/BuildSpaceTest.java" "$android/tests/SaveImportTest.java" "$android/tests/PlayPauseTest.java"
for test in BuildQueueTest ConsoleBuilderTest BuildTimingTest BuildSpaceTest SaveImportTest HomebrewTest PlayPauseTest; do
    java -cp "$work/classes:$jar" "io.github.pocketnative.$test"
done
java -cp "$work/classes:$jar" io.github.pocketnative.TruncationProof "$work"
printf '%s\n' 'All three JVM tests passed.'

if [[ $# -lt 2 ]]; then
    exit
fi

cat > "$work/settings.gradle" <<'EOF'
pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositories { google(); mavenCentral() }
}
rootProject.name = 'pocket-native-android-tests'
EOF
cat > "$work/build.gradle" <<'EOF'
plugins {
    id 'com.android.application' version '8.13.0'
}
def source = providers.gradleProperty('pocketNativeAndroidSource').get()
android {
    namespace 'org.andr36oid.pocketnative'
    compileSdk 34
    defaultConfig {
        minSdk 30
        targetSdk 34
    }
    compileOptions {
        sourceCompatibility JavaVersion.VERSION_11
        targetCompatibility JavaVersion.VERSION_11
    }
    sourceSets {
        main {
            manifest.srcFile 'AndroidManifest.xml'
            java.srcDirs = [source + '/java']
        }
        test.java.srcDirs = [source + '/tests/robolectric']
    }
    testOptions {
        unitTests.all {
            systemProperty 'java.io.tmpdir', projectDir.absolutePath
            if (providers.gradleProperty('robolectricOfflineDir').isPresent()) {
                systemProperty 'robolectric.offline', 'true'
                systemProperty 'robolectric.dependency.dir', providers.gradleProperty('robolectricOfflineDir').get()
            }
        }
    }
}
dependencies {
    testImplementation 'junit:junit:4.13.2'
    testImplementation 'org.robolectric:robolectric:4.16'
}
EOF
printf '%s\n' '<manifest />' > "$work/AndroidManifest.xml"
printf '%s\n' "sdk.dir=$ANDROID_SDK_ROOT" > "$work/local.properties"
printf '%s\n' 'android.useAndroidX=true' > "$work/gradle.properties"
options=()
if [[ -n ${ROBOLECTRIC_OFFLINE_DIR:-} ]]; then
    options+=(--offline "-ProbolectricOfflineDir=$ROBOLECTRIC_OFFLINE_DIR")
fi
"$2" -p "$work" --console=plain --max-workers=4 "-PpocketNativeAndroidSource=$android" \
    "${options[@]}" testDebugUnitTest
printf 'Robolectric results at %s/build/test-results/testDebugUnitTest\n' "$work"

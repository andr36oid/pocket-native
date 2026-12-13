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
javac --release 11 -cp "$jar" -d "$work/classes" "${sources[@]}" \
    "$android/tests/BuildQueueTest.java" "$android/tests/ConsoleBuilderTest.java" "$android/tests/TruncationProof.java" "$android/tests/BuildTimingTest.java" "$android/tests/BuildSpaceTest.java" "$android/tests/SaveImportTest.java"
for test in BuildQueueTest ConsoleBuilderTest BuildTimingTest BuildSpaceTest SaveImportTest; do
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

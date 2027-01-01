# Recommendations-only channel validation

The rules test is independent of Android and account data. From the repository root, using JDK 17:

    out=$(mktemp -d)
    javac --release 8 -d "$out" leanbackassistant/src/main/java/com/liskovsoft/leanbackassistant/channels/RecommendedPreviewRules.java leanbackassistant/tests/RecommendedPreviewRulesTest.java
    java -cp "$out" com.liskovsoft.leanbackassistant.channels.RecommendedPreviewRulesTest
    rm -rf "$out"

To compile the Android integration with the project's configured SDK:

    ./gradlew --no-daemon --max-workers=2 --configure-on-demand :leanbackassistant:assembleStbetaDebug :common:compileStbetaDebugJavaWithJavac

These checks do not substitute for testing the channel on a TV device with an opt-in account and a launcher able to read standard PreviewProgram rows.

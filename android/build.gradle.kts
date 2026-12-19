plugins {
    id("com.android.application") version "9.4.0" apply false
    id("org.jetbrains.kotlin.jvm") version "2.2.10" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.2.10" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.10" apply false
    id("com.google.devtools.ksp") version "2.3.12" apply false
}
// Keep both sides of the opt-in A/B comparison outside the normal APK output.
val statisticsC = providers.gradleProperty("statisticsC").orNull
require(statisticsC == null || statisticsC == "enabled" && !providers.gradleProperty("scoringProbe").isPresent) {
    "Use -PstatisticsC=enabled separately from scoringProbe."
}
val pitchesD = providers.gradleProperty("pitchesD").orNull
require(pitchesD == null || pitchesD == "enabled" && statisticsC == null && !providers.gradleProperty("scoringProbe").isPresent) {
    "Use -PpitchesD=enabled separately from statisticsC and scoringProbe."
}
val seasonPlay = providers.gradleProperty("seasonPlay").orNull
require(seasonPlay == null || seasonPlay == "enabled" && pitchesD == null && statisticsC == null &&
    !providers.gradleProperty("scoringProbe").isPresent) { "Use -PseasonPlay=enabled on its own." }
val buildRoot = when {
    seasonPlay != null -> "../output/kmp-season-play/android/build"
    pitchesD != null -> "../output/kmp-d/android/build"
    statisticsC != null -> "../output/kmp-c/android/build"
    else -> when (val mode = providers.gradleProperty("scoringProbe").orNull) {
        null -> "../output/cache/android/build"
        "baseline", "enabled" -> "../output/kmp-ab/android/$mode/build"
        else -> error("scoringProbe must be baseline or enabled")
    }
}
subprojects {
    layout.buildDirectory.set(rootProject.layout.projectDirectory.dir("$buildRoot/${project.name}"))
}

import org.jetbrains.kotlin.gradle.plugin.mpp.apple.XCFramework
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    kotlin("multiplatform") version "2.5.0"
    kotlin("plugin.serialization") version "2.5.0"
}
val liveScoring = providers.gradleProperty("liveScoring").orNull == "enabled"
val seasonPlay = providers.gradleProperty("seasonPlay").orNull == "enabled"
val pitches = seasonPlay || providers.gradleProperty("pitchesD").orNull == "enabled"
val outputGroup = when {
    liveScoring -> "kmp-live"
    seasonPlay -> "kmp-season-play"
    pitches -> "kmp-d"
    providers.gradleProperty("statisticsC").orNull == "enabled" -> "kmp-c"
    else -> "kmp-ab"
}
layout.buildDirectory.set(layout.projectDirectory.dir("../../output/$outputGroup"))
kotlin {
    // Keep the ABI readable by the current Android compiler without bypassing metadata checks.
    compilerOptions {
        languageVersion.set(KotlinVersion.KOTLIN_2_2)
        apiVersion.set(KotlinVersion.KOTLIN_2_2)
    }
    jvm { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }
    val framework = XCFramework("ScoringKit")
    listOf(iosArm64(), iosSimulatorArm64()).forEach {
        it.binaries.framework {
            baseName = "ScoringKit"
            isStatic = true
            binaryOption("bundleId", "cc.baseballmaster.ScoringKit")
            framework.add(this)
        }
    }
    sourceSets {
        if (seasonPlay) {
            commonMain { kotlin.srcDir("src/seasonPlayMain/kotlin") }
            commonTest { kotlin.srcDir("src/seasonPlayTest/kotlin") }
        }
        if (liveScoring) {
            // Keep the live rule and statistics APIs separate from experimental launchers.
            configureEach {
                if (name.endsWith("Test")) kotlin.exclude("**/*.kt")
                else kotlin.include("**/scoring/rules/LiveScoring.kt", "**/scoring/Season*.kt",
                    "**/scoring/VenueCalendar.kt", "**/scoring/ScoringInput.kt")
            }
        } else {
            if (!pitches) configureEach {
                // The A-C verification hosts also compile the regular GameStore adapter.
                kotlin.exclude("**/scoring/PitchEngine*.kt")
                kotlin.exclude { !it.isDirectory && "/scoring/rules/" in it.path && it.name != "LiveScoring.kt" }
            }
        }
        commonMain.dependencies { implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0") }
        commonTest.dependencies { implementation(kotlin("test")) }
    }
}

// Share one checked-in oracle across JVM, iOS tests and both native adapters.
// Only the test compilation sees the generated constant.
val embedPilot = tasks.register("embedPilot") {
    val fixtures = mutableMapOf(
        "PILOT" to layout.projectDirectory.file("../../contracts/scoring-ab/pilot.json"),
        "SEASON" to layout.projectDirectory.file("../../contracts/statistics-c/season.json"),
        "LEGACY_SEASON" to layout.projectDirectory.file("../../contracts/statistics-c/legacy.json")
    )
    if (pitches) fixtures["PITCHES"] = layout.projectDirectory.file("../../contracts/pitches-d/cases.json")
    if (seasonPlay) fixtures["SERIES"] = layout.projectDirectory.file("../../contracts/season-play/series.json")
    val target = layout.buildDirectory.dir("generated/pilot")
    inputs.files(fixtures.values)
    outputs.dir(target)
    doLast {
        val file = target.get().file("PilotFixture.kt").asFile
        file.parentFile.mkdirs()
        file.writeText("package cc.baseballmaster.scoring\n" + fixtures.entries.joinToString("\n") { (key, input) ->
            val json = input.asFile.readText()
            check('$' !in json && "\"\"\"" !in json)
            "internal const val $key = \"\"\"" + json + "\"\"\""
        } + "\n")
    }
}
kotlin.sourceSets.commonTest { kotlin.srcDir(embedPilot) }

// Manual, bounded desktop measurement. The application does not link the benchmark or its input.
tasks.register<JavaExec>("measureSeason") {
    val suite = kotlin.targets.getByName("jvm").compilations.getByName("test")
    dependsOn("jvmTestClasses")
    classpath(suite.output.allOutputs, suite.runtimeDependencyFiles)
    mainClass.set("cc.baseballmaster.scoring.SeasonBenchmarkKt")
    maxHeapSize = "1g"
}

if (pitches) {
    val fixtures = layout.projectDirectory.dir("../../contracts/fixtures")
    tasks.withType<Test>().configureEach {
        inputs.dir(fixtures)
        environment("BM_FIXTURES", fixtures.asFile.absolutePath)
        testLogging.showStandardStreams = true
    }
}

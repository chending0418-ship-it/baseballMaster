import org.jetbrains.kotlin.gradle.plugin.mpp.apple.XCFramework
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins { kotlin("multiplatform") version "2.5.0" }
layout.buildDirectory.set(layout.projectDirectory.dir("../../output/kmp-ab"))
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
        commonMain.dependencies { implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0") }
        commonTest.dependencies { implementation(kotlin("test")) }
    }
}

// Share one checked-in oracle across JVM, iOS tests and both native adapters.
// Only the test compilation sees the generated constant.
val embedPilot = tasks.register("embedPilot") {
    val fixture = layout.projectDirectory.file("../../contracts/scoring-ab/pilot.json")
    val target = layout.buildDirectory.dir("generated/pilot")
    inputs.file(fixture)
    outputs.dir(target)
    doLast {
        val json = fixture.asFile.readText()
        check('$' !in json && "\"\"\"" !in json)
        val file = target.get().file("PilotFixture.kt").asFile
        file.parentFile.mkdirs()
        file.writeText("package cc.baseballmaster.scoring\ninternal const val PILOT = \"\"\"" + json + "\"\"\"\n")
    }
}
kotlin.sourceSets.commonTest { kotlin.srcDir(embedPilot) }

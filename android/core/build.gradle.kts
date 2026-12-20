plugins { id("org.jetbrains.kotlin.jvm"); id("org.jetbrains.kotlin.plugin.serialization") }
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.zxing:core:3.5.3")
    testImplementation("junit:junit:4.13.2")
}
tasks.test { systemProperty("parity.fixtures", rootProject.file("../contracts/fixtures/android-parity").absolutePath) }

// LiveScoring is compiled verbatim in regular builds. Compile the surrounding
// common reducers against Android's existing Room/wire types. Only their
// package and imports differ. A lab APK also has an independent reference
// jar, so place the entire live path in its own namespace in that case.
val commonRules = rootProject.file("../shared/scoring-engine/src/commonMain/kotlin/cc/baseballmaster/scoring/rules")
val referenceJar = listOf("seasonPlay", "pitchesD", "statisticsC", "scoringProbe").any {
    providers.gradleProperty(it).orNull == "enabled"
}
val liveScoringSources = tasks.register<Sync>("liveScoringSources") {
    if (!referenceJar) from(commonRules) { include("LiveScoring.kt") }
    from(commonRules) {
        if (referenceJar) include("LiveScoring.kt")
        include(
            "MatchEngine.kt", "LineupReplay.kt", "PitchDecision.kt", "BattingDecision.kt",
            "PitcherInningUsage.kt", "RunAdjudication.kt", "HalfInningRuns.kt",
        )
        val imports = if (referenceJar) "" else "\nimport cc.baseballmaster.scoring.rules.*"
        filter { line: String ->
            if (line == "package cc.baseballmaster.scoring.rules")
                "package cc.baseballmaster.scoring.live\n\nimport cc.baseballmaster.core.*$imports"
            else line
        }
    }
    inputs.property("referenceJar", referenceJar)
    into(layout.buildDirectory.dir("generated/liveScoring"))
}
kotlin.sourceSets.named("main") { kotlin.srcDir(liveScoringSources) }

// Compile the production statistics API directly from KMP. An isolated
// namespace keeps optional reference JARs independent in parity builds.
val seasonSources = tasks.register<Sync>("seasonSources") {
    val shared = rootProject.file("../shared/scoring-engine/src")
    val pkg = "kotlin/cc/baseballmaster/scoring"
    from(shared.resolve("commonMain/$pkg")) {
        include("Season*.kt", "ScoringInput.kt")
        var expectDeclaration = false
        filter { line: String ->
            if (line.startsWith("internal expect class VenueCalendar")) expectDeclaration = true
            if (expectDeclaration) {
                if (line == "}") expectDeclaration = false
                null
            } else line
        }
    }
    from(shared.resolve("jvmMain/$pkg")) {
        include("VenueCalendar.kt")
        filter { line: String -> line.replace("actual ", "") }
    }
    filter { line: String ->
        if (line == "package cc.baseballmaster.scoring") "package cc.baseballmaster.scoring.live.statistics" else line
    }
    into(layout.buildDirectory.dir("generated/liveStatistics"))
}
kotlin.sourceSets.named("main") {
    kotlin.srcDir(seasonSources)
    kotlin.srcDir("src/statisticsC/kotlin")
}

kotlin.sourceSets.named("test") { kotlin.srcDir("src/statisticsCTest/kotlin") }
tasks.test {
    val fixtures = rootProject.file("../contracts/statistics-c")
    inputs.dir(fixtures)
    systemProperty("statisticsC.fixtures", fixtures.absolutePath)
}

if (providers.gradleProperty("seasonPlay").orNull == "enabled") {
    val shared = rootProject.file(providers.environmentVariable("BM_KMP_ROOT").getOrElse(".."))
    dependencies { testImplementation(files(shared.resolve("output/kmp-season-play/libs/scoring-engine-jvm.jar"))) }
    kotlin.sourceSets.named("test") { kotlin.srcDir("src/seasonPlayTest/kotlin") }
    tasks.test {
        val fixtures = shared.resolve("contracts/statistics-c")
        inputs.dir(fixtures)
        systemProperty("relations.fixtures", fixtures.absolutePath)
        testLogging.showStandardStreams = true
    }
}

if (providers.gradleProperty("pitchesD").orNull == "enabled") {
    val shared = rootProject.file(providers.environmentVariable("BM_KMP_ROOT").getOrElse(".."))
    val jar = shared.resolve("output/kmp-d/libs/scoring-engine-jvm.jar")
    check(jar.isFile) { "Build the D scoring-engine JVM jar in $shared first" }
    dependencies { implementation(files(jar)) }
    kotlin.sourceSets.named("main") { kotlin.srcDir("src/pitchesD/kotlin") }
    kotlin.sourceSets.named("test") { kotlin.srcDir("src/pitchesDTest/kotlin") }
    tasks.test {
        val fixtures = shared.resolve("contracts/pitches-d")
        inputs.dir(fixtures)
        systemProperty("pitchesD.fixtures", fixtures.absolutePath)
        testLogging.showStandardStreams = true
    }
}

if (providers.gradleProperty("statisticsC").orNull == "enabled") {
    val shared = rootProject.file(providers.environmentVariable("BM_KMP_ROOT").getOrElse(".."))
    val jar = shared.resolve("output/kmp-c/libs/scoring-engine-jvm.jar")
    check(jar.isFile) { "Run scripts/kmp/build.sh stats-jvm in $shared first" }
    dependencies { implementation(files(jar)) }
    tasks.test {
        val cases = shared.resolve("contracts/statistics-c")
        inputs.dir(cases)
        systemProperty("statisticsC.fixtures", cases.absolutePath)
        testLogging.showStandardStreams = true
    }
}

// Deliberately absent from routine builds, including release. The shared JAR is built separately.
if (providers.gradleProperty("scoringProbe").orNull == "enabled") {
    val shared = rootProject.file(providers.environmentVariable("BM_KMP_ROOT").getOrElse(".."))
    val jar = shared.resolve("output/kmp-ab/libs/scoring-engine-jvm.jar")
    val fixture = shared.resolve("contracts/scoring-ab/pilot.json")
    check(jar.isFile && fixture.isFile) { "Build the scoring probe and provide contracts/scoring-ab/pilot.json under $shared" }
    dependencies { implementation(files(jar)) }
    kotlin.sourceSets.named("main") { kotlin.srcDir("src/scoringProbe/kotlin") }
    kotlin.sourceSets.named("test") {
        kotlin.srcDirs("src/scoringProbeChecks/kotlin", "src/scoringProbeTest/kotlin")
    }
    tasks.test {
        inputs.file(fixture)
        systemProperty("scoringProbe.fixture", fixture.absolutePath)
        testLogging.showStandardStreams = true
    }
}

// Generated wire files are validation artifacts, never reference-fixture replacements.
tasks.test {
    providers.environmentVariable("BM_IOS_FIXTURES").orNull?.takeIf { it.isNotBlank() }?.let {
        inputs.dir(file(it))
    }
    systemProperty("wire.output", rootProject.file("../output/validation/android/an04-wire-exchange/kotlin").absolutePath)
    outputs.dir(rootProject.file("../output/validation/android/an04-wire-exchange/kotlin"))
    exclude("**/AppleSwiftWireReturnTest.class")
    exclude("**/TeamDirectoryIntegrationTest.class")
    exclude("**/StandaloneLiveIntegrationTest.class")
    exclude("**/AppleCommandStateReturnTest.class")
    exclude("**/AppleSwiftSessionTest.class")
}
tasks.register<Test>("liveServiceTest") {
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    include("**/StandaloneLiveIntegrationTest.class")
    systemProperty("parity.fixtures", rootProject.file("../contracts/fixtures/android-parity").absolutePath)
    inputs.files(rootProject.file("../scripts/android/an06-local-live.mjs"))
    inputs.files(fileTree(rootProject.file("../live")) { include("*.mjs") })
}
// Node 24 is only needed for this explicit, isolated existing-service integration.
tasks.register<Test>("teamServiceTest") {
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    include("**/TeamDirectoryIntegrationTest.class")
    systemProperty("parity.fixtures", rootProject.file("../contracts/fixtures/android-parity").absolutePath)
    inputs.files(rootProject.file("../scripts/android/an05-local-service.mjs"))
    inputs.files(fileTree(rootProject.file("../collaboration")) { include("*.mjs") })
}
// Explicit second leg of Kotlin -> original Swift models -> Kotlin. Missing artifacts fail.
tasks.register<Test>("swiftWireTest") {
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    include("**/AppleSwiftWireReturnTest.class")
    inputs.dir(providers.gradleProperty("swiftWireDirectory"))
    systemProperty("swift.wire.directory", providers.gradleProperty("swiftWireDirectory").orElse("").get())
    systemProperty("parity.fixtures", rootProject.file("../contracts/fixtures/android-parity").absolutePath)
}
tasks.register<Test>("swiftCommandStateTest") {
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    include("**/AppleCommandStateReturnTest.class")
    inputs.dir(providers.gradleProperty("swiftCommandDirectory"))
    systemProperty("swift.command.directory", providers.gradleProperty("swiftCommandDirectory").orElse("").get())
}
tasks.register<Test>("swiftSessionTest") {
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    include("**/AppleSwiftSessionTest.class")
    inputs.file(providers.gradleProperty("swiftCoreBinary"))
    systemProperty("swift.core.binary", providers.gradleProperty("swiftCoreBinary").orElse("").get())
    systemProperty("parity.fixtures", rootProject.file("../contracts/fixtures/android-parity").absolutePath)
}

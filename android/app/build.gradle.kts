plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}
// Internal probes have separate launchers and use only the preview signing identity.
val internalProbe = listOf("scoringProbe", "seasonPlay", "pitchesD", "statisticsC")
    .any { providers.gradleProperty(it).isPresent }
android {
    namespace = "cc.baseballmaster.scorekeeper"
    compileSdk = 37
    buildToolsVersion = "37.0.0"
    defaultConfig {
        // Existing website installations use this permanent ID. Changing it loses in-place updates.
        applicationId = "cc.baseballmaster.scorekeeper.preview"
        minSdk = 31
        targetSdk = 37
        versionCode = 39
        versionName = "1.0.0"
        manifestPlaceholders["launcherLabel"] = "棒球大师预览"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildTypes {
        release {
            // Keep the production artifact unsigned until the offline signing step.
            if (internalProbe) signingConfig = signingConfigs.getByName("debug")
            else manifestPlaceholders["launcherLabel"] = "棒球比赛记录大师"
            isMinifyEnabled = false
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    testOptions { unitTests.isIncludeAndroidResources = true }
    if (providers.gradleProperty("seasonPlay").orNull == "enabled") {
        val shared = rootProject.file(providers.environmentVariable("BM_KMP_ROOT").getOrElse(".."))
        defaultConfig.applicationIdSuffix = ".seasonplay"
        sourceSets.getByName("main").apply {
            manifest.srcFile("src/seasonPlay/AndroidManifest.xml")
            kotlin.directories.add("src/seasonPlay/kotlin")
        }
        sourceSets.getByName("test").kotlin.directories.add("src/seasonPlayTest/kotlin")
        val series = tasks.register<Sync>("prepareOfflineSeries") {
            from(shared.resolve("contracts/season-play")) { include("series.json") }
            into(layout.buildDirectory.dir("offlineSeries"))
        }
        tasks.matching { it.name.endsWith("AndroidTestAssets") }.configureEach { dependsOn(series) }
        sourceSets.getByName("androidTest").apply {
            kotlin.directories.add("src/seasonPlayAndroidTest/kotlin")
            assets.directories.add(layout.buildDirectory.dir("offlineSeries").get().asFile.absolutePath)
        }
    }
    if (providers.gradleProperty("pitchesD").orNull == "enabled") {
        // A separate, offline launcher with no entry into the production Room or sharing workflows.
        defaultConfig.applicationIdSuffix = ".pitchesd"
        sourceSets.getByName("main").apply {
            manifest.srcFile("src/pitchesD/AndroidManifest.xml")
            kotlin.directories.add("src/pitchesD/kotlin")
        }
        val shared = rootProject.file(providers.environmentVariable("BM_KMP_ROOT").getOrElse(".."))
        val cases = tasks.register<Sync>("preparePitchFixtures") {
            from(shared.resolve("contracts/pitches-d")) { include("cases.json") }
            into(layout.buildDirectory.dir("pitchFixtures"))
        }
        tasks.matching { it.name.endsWith("AndroidTestAssets") }.configureEach { dependsOn(cases) }
        sourceSets.getByName("androidTest").apply {
            kotlin.directories.add("src/pitchesDAndroidTest/kotlin")
            assets.directories.add(layout.buildDirectory.dir("pitchFixtures").get().asFile.absolutePath)
        }
    }
    if (providers.gradleProperty("statisticsC").orNull == "enabled") {
        val shared = rootProject.file(providers.environmentVariable("BM_KMP_ROOT").getOrElse(".."))
        val fixtures = tasks.register<Sync>("prepareSeasonFixtures") {
            from(shared.resolve("contracts/statistics-c")) { include("legacy.json") }
            from(shared.resolve("contracts/scoring-ab")) { include("pilot.json") }
            into(layout.buildDirectory.dir("seasonFixtures"))
        }
        tasks.matching { it.name.endsWith("AndroidTestAssets") }.configureEach { dependsOn(fixtures) }
        sourceSets.getByName("main").kotlin.directories.add("src/statisticsC/kotlin")
        sourceSets.getByName("androidTest").apply {
            kotlin.directories.add("src/statisticsCAndroidTest/kotlin")
            assets.directories.add(layout.buildDirectory.dir("seasonFixtures").get().asFile.absolutePath)
        }
    } else {
        sourceSets.getByName("main").kotlin.directories.add("src/classicStatistics/kotlin")
    }
    val statsSample = tasks.register<Sync>("prepareStatisticsSample") {
        from(rootProject.file("../contracts/statistics-c")) { include("season.json") }
        into(layout.buildDirectory.dir("statisticsSample"))
    }
    tasks.matching { it.name.endsWith("AndroidTestAssets") }.configureEach { dependsOn(statsSample) }
    sourceSets.getByName("androidTest").assets.directories.add(layout.buildDirectory.dir("statisticsSample").get().asFile.absolutePath)
    sourceSets.getByName("androidTest").assets.srcDir(rootProject.file("../contracts/fixtures/android-parity/backup"))
    sourceSets.getByName("androidTest").assets.srcDir(rootProject.file("../contracts/fixtures/android-parity/team-archive"))
    sourceSets.getByName("androidTest").assets.srcDir(rootProject.file("../BaseballMaster/Assets.xcassets/AppIcon.appiconset"))
    if (providers.gradleProperty("scoringProbe").orNull == "enabled") {
        val shared = rootProject.file(providers.environmentVariable("BM_KMP_ROOT").getOrElse(".."))
        sourceSets.getByName("androidTest").apply {
            kotlin.directories.add("src/scoringProbeAndroidTest/kotlin")
            kotlin.directories.add(rootProject.file("core/src/scoringProbeChecks/kotlin").absolutePath)
            assets.directories.add(shared.resolve("contracts/scoring-ab").absolutePath)
        }
    }
    // Synthetic interoperability inputs are optional, and only go into the instrumentation APK.
    providers.environmentVariable("BM_IOS_FIXTURES").orNull?.takeIf { it.isNotBlank() }?.let {
        sourceSets.getByName("androidTest").assets.srcDir(file(it))
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}
ksp { arg("room.schemaLocation", "$projectDir/schemas") }
dependencies {
    implementation(project(":core"))
    if (providers.gradleProperty("seasonPlay").orNull == "enabled") {
        val shared = rootProject.file(providers.environmentVariable("BM_KMP_ROOT").getOrElse(".."))
        val jar = shared.resolve("output/kmp-season-play/libs/scoring-engine-jvm.jar")
        check(jar.isFile) { "Build the season-play JVM jar in $shared first" }
        implementation(files(jar))
    }
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.window:window:1.5.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.room:room-runtime:2.8.5")
    implementation("androidx.room:room-ktx:2.8.5")
    ksp("androidx.room:room-compiler:2.8.5")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:rules:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}

// Pure file-store verification does not need an emulator or Android runtime.
tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    providers.environmentVariable("BM_IOS_FIXTURES").orNull?.takeIf { it.isNotBlank() }?.let {
        inputs.dir(file(it))
        // Regenerate return files when an exchange is requested, even after an ordinary test run.
        outputs.upToDateWhen { false }
    }
    maxHeapSize = "2g"
    systemProperty("apple.source.output", rootProject.file("../output/validation/android/an04-source-roundtrip/kotlin").absolutePath)
    outputs.dir(rootProject.file("../output/validation/android/an04-source-roundtrip/kotlin"))
    systemProperty("robolectric.dependency.repo.url", providers.gradleProperty("robolectricRepository").orElse("https://repo.maven.apache.org/maven2").get())
    systemProperty("maven.repo.local", rootProject.file("../output/cache/android/robolectric").absolutePath)
    systemProperty("parity.fixtures", rootProject.file("../contracts/fixtures/android-parity").absolutePath)
}

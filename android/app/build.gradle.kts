import java.util.Properties
import java.util.zip.ZipFile

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jlleitschuh.gradle.ktlint")
}

val versionPropsFile = rootProject.file("../version.properties")
val versionProps =
    Properties().apply {
        if (versionPropsFile.isFile) {
            versionPropsFile.inputStream().use(::load)
        }
    }
val localPropsFile = rootProject.file("local.properties")
val localProps =
    Properties().apply {
        if (localPropsFile.isFile) {
            localPropsFile.inputStream().use(::load)
        }
    }
val googleDriveEnabled =
    providers
        .gradleProperty("googleDriveEnabled")
        .orElse(providers.environmentVariable("ENTANGLE_GOOGLE_DRIVE_ENABLED"))
        .orElse(localProps.getProperty("ENTANGLE_GOOGLE_DRIVE_ENABLED", "false"))
        .map { it.toBooleanStrict() }

val posthogApiKey =
    providers
        .gradleProperty("posthogApiKey")
        .orElse(providers.environmentVariable("POSTHOG_API_KEY"))
        .orElse(localProps.getProperty("POSTHOG_API_KEY", ""))

val posthogHost =
    providers
        .gradleProperty("posthogHost")
        .orElse(providers.environmentVariable("POSTHOG_HOST"))
        .orElse(localProps.getProperty("POSTHOG_HOST", "https://us.i.posthog.com"))

val telemetryTesterAlias =
    providers
        .gradleProperty("telemetryTesterAlias")
        .orElse(providers.environmentVariable("ENTANGLE_TESTER_ALIAS"))
        .orElse(localProps.getProperty("ENTANGLE_TESTER_ALIAS", "tester_01"))

fun escapeBuildConfigString(raw: String): String = "\"${raw.replace("\\", "\\\\").replace("\"", "\\\"")}\""

val resolvedVersionName =
    providers
        .gradleProperty("versionName")
        .orElse(versionProps.getProperty("VERSION_NAME", "0.1.0"))
        .get()
val resolvedVersionCode =
    providers
        .gradleProperty("versionCode")
        .map { it.toInt() }
        .orElse(versionProps.getProperty("VERSION_CODE", "1").toInt())
        .get()

val nativeAbis = providers.gradleProperty("rustAbis").orElse("arm64-v8a,x86_64")
val buildRust by tasks.registering(Exec::class) {
    workingDir(rootProject.projectDir.parentFile)
    commandLine("bash", "infrastructure/android-build/build-rust.sh", nativeAbis.get())
    inputs.files(fileTree("../../rust") { exclude("target/**") })
    inputs.file("../../infrastructure/android-build/build-rust.sh")
    inputs.file("../../infrastructure/android-build/stage-onnx-runtime.sh")
    inputs.property("abis", nativeAbis)
    outputs.dir("src/main/jniLibs")
    outputs.dir("src/main/kotlin/uniffi")
}

val bundleSemanticModel = providers.gradleProperty("bundleSemanticModel").map { it.toBooleanStrict() }.orElse(false)
val generatedEmbeddingAssets = layout.buildDirectory.dir("generated/entangleEmbedding/assets")
val stageBundledEmbedding by tasks.registering(Exec::class) {
    val script = rootProject.file("../infrastructure/android-build/stage-embedding-model.py")
    val asset = generatedEmbeddingAssets.map { it.file("embeddings/all-MiniLM-L6-v2.zip") }
    commandLine("python3", script, asset.get().asFile)
    inputs.file(script)
    inputs.file(rootProject.file("../docs/local-inference.md"))
    outputs.file(asset)
}

android {
    namespace = "dev.entangle.app"
    compileSdk = 36
    buildToolsVersion = "36.0.0"
    ndkVersion = "28.2.13676358"
    defaultConfig {
        applicationId = "dev.entangle.app"
        minSdk = 28
        targetSdk = 36
        versionCode = resolvedVersionCode
        versionName = resolvedVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        val resolvedPosthogHost = posthogHost.get().trim().ifBlank { "https://us.i.posthog.com" }
        val resolvedTesterAlias = telemetryTesterAlias.get().trim().ifBlank { "tester_01" }
        buildConfigField("boolean", "GOOGLE_DRIVE_ENABLED", googleDriveEnabled.get().toString())
        buildConfigField("String", "POSTHOG_API_KEY", escapeBuildConfigString(posthogApiKey.get().trim()))
        buildConfigField("String", "POSTHOG_HOST", escapeBuildConfigString(resolvedPosthogHost))
        buildConfigField("String", "TELEMETRY_TESTER_ALIAS", escapeBuildConfigString(resolvedTesterAlias))
        ndk { abiFilters += nativeAbis.get().split(",") }
    }
    signingConfigs {
        create("release") {
            val keystorePath = System.getenv("ANDROID_KEYSTORE_PATH")
            if (!keystorePath.isNullOrBlank()) {
                storeFile = file(keystorePath)
                storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ANDROID_KEY_ALIAS")
                keyPassword = System.getenv("ANDROID_KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        debug {
            versionNameSuffix = "-debug"
            buildConfigField("boolean", "TELEMETRY_DEFAULT_ENABLED", "true")
            val hasCiKeystore = !System.getenv("ANDROID_KEYSTORE_PATH").isNullOrBlank()
            if (hasCiKeystore) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        release {
            buildConfigField("boolean", "TELEMETRY_DEFAULT_ENABLED", "false")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            val hasReleaseKeystore = !System.getenv("ANDROID_KEYSTORE_PATH").isNullOrBlank()
            if (hasReleaseKeystore) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        // Release-shaped, installable, profileable target for macrobenchmarks.
        create("benchmark") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
            isDebuggable = false
            isMinifyEnabled = false
            isShrinkResources = false
        }
    }
    if (bundleSemanticModel.get()) {
        sourceSets.getByName("release").assets.srcDir(files(generatedEmbeddingAssets).builtBy(stageBundledEmbedding))
    }
    sourceSets {
        // The benchmark variant is release-shaped, so it uses the release diagnostics stub.
        getByName("benchmark").java.srcDir("src/release/kotlin")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    androidResources {
        noCompress += listOf("litertlm")
    }
    testOptions { unitTests.isReturnDefaultValues = true }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}
val hostQuickJsNativesDir = layout.buildDirectory.dir("hostQuickJsNatives")
val hostQuickJsJni by configurations.creating { isTransitive = false }

val stageHostQuickJsNatives by tasks.registering {
    val outDir = hostQuickJsNativesDir
    inputs.files(hostQuickJsJni)
    outputs.dir(outDir)
    doLast {
        val targetDir = outDir.get().asFile.apply { mkdirs() }
        val os = System.getProperty("os.name").lowercase()
        val arch = System.getProperty("os.arch").lowercase()
        val entryPath =
            when {
                "mac" in os && ("aarch64" in arch || "arm64" in arch) -> "jni/macos_aarch64/libquickjs.dylib"
                "mac" in os -> "jni/macos_x64/libquickjs.dylib"
                "win" in os -> "jni/windows_x64/quickjs.dll"
                "aarch64" in arch || "arm64" in arch -> "jni/linux_aarch64/libquickjs.so"
                else -> "jni/linux_x64/libquickjs.so"
            }
        val jar = hostQuickJsJni.files.firstOrNull { it.extension == "jar" } ?: return@doLast
        ZipFile(jar).use { zip ->
            val entry = zip.getEntry(entryPath) ?: return@use
            val outFile = targetDir.resolve(entry.name.substringAfterLast('/'))
            zip.getInputStream(entry).use { input -> outFile.outputStream().use { input.copyTo(it) } }
        }
    }
}

kotlin { jvmToolchain(17) }
tasks.named("preBuild") { dependsOn(buildRust) }
tasks.withType<Test>().configureEach {
    dependsOn(stageHostQuickJsNatives)
    doFirst {
        val existing = System.getProperty("java.library.path").orEmpty()
        val staged = hostQuickJsNativesDir.get().asFile.absolutePath
        systemProperty("java.library.path", if (existing.isBlank()) staged else "$staged:$existing")
        System.getProperty("entangleLivePluginTest")?.let {
            systemProperty("entangleLivePluginTest", it)
            systemProperty("java.net.preferIPv4Stack", "true")
        }
    }
    testLogging {
        showStandardStreams = true
    }
}
if (bundleSemanticModel.get()) {
    tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(stageBundledEmbedding) }
}

tasks.register("checkReleaseApkSize") {
    dependsOn("assembleRelease")
    doLast {
        check(nativeAbis.get() == "arm64-v8a") { "Run this size check with -PrustAbis=arm64-v8a." }
        val existing =
            layout.buildDirectory
                .dir("outputs/apk/release")
                .get()
                .asFile
                .resolve("app-release.apk")
                .takeIf { it.isFile && !System.getenv("ANDROID_KEYSTORE_PATH").isNullOrBlank() }
        val apk =
            existing ?: layout.buildDirectory
                .file("outputs/apk/release/app-release-unsigned.apk")
                .get()
                .asFile
        check(apk.isFile) { "The arm64 release APK is missing." }
        val abi =
            ZipFile(apk).use { zip ->
                zip
                    .entries()
                    .asSequence()
                    .map { it.name }
                    .filter { it.startsWith("lib/") && it.endsWith(".so") }
                    .map { it.split('/')[1] }
                    .toSet()
            }
        check(abi == setOf("arm64-v8a")) { "Expected an arm64-only APK, got $abi." }
        logger.lifecycle("arm64 release APK: ${apk.length()} bytes")
        check(apk.length() < 100_000_000L) { "Release APK must be under 100 MB." }
    }
}

tasks.matching { it.name.startsWith("compile") && it.name.endsWith("Kotlin") }.configureEach {
    dependsOn(buildRust)
}
ktlint {
    version.set("1.5.0")
    filter { exclude("**/uniffi/**") }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.06.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3:1.5.0-alpha18")
    implementation("androidx.compose.material3:material3-window-size-class:1.5.0-alpha18")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.browser:browser:1.9.0")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("io.github.dokar3:quickjs-kt:1.0.1")
    implementation("org.jsoup:jsoup:1.24.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.navigation:navigation-compose:2.9.4")
    implementation("androidx.work:work-runtime-ktx:2.10.4")
    implementation("com.google.android.gms:play-services-auth:22.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("net.java.dev.jna:jna:5.17.0@aar")
    implementation("com.posthog:posthog-android:4.3.4")
    implementation("com.google.mediapipe:tasks-audio:1.5.0") {
        exclude(group = "com.google.android.datatransport")
    }
    implementation("androidx.media3:media3-common:1.11.1")
    implementation("androidx.media3:media3-session:1.11.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    hostQuickJsJni("io.github.dokar3:quickjs-kt-jvm:1.0.1")
    androidTestImplementation(composeBom)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}

tasks.register("dependencyInventory") {
    description = "Record resolved Android runtime and test coordinates for license review."
    doLast {
        val coordinates = sortedMapOf<String, MutableSet<String>>()
        listOf("debugRuntimeClasspath", "debugAndroidTestRuntimeClasspath").forEach { scope ->
            configurations.getByName(scope).incoming.resolutionResult.allComponents.forEach { component ->
                component.moduleVersion?.let { module ->
                    if (component.id is org.gradle.api.artifacts.component.ModuleComponentIdentifier) {
                        coordinates.getOrPut("${module.group}:${module.name}:${module.version}") { sortedSetOf() }.add(scope)
                    }
                }
            }
        }
        val output = rootProject.file("../docs/android-dependency-coordinates.tsv")
        output.writeText(
            "coordinate\tscopes\n" + coordinates.entries.joinToString("\n") { "${it.key}\t${it.value.joinToString(",")}" } + "\n",
        )
        logger.lifecycle("Recorded ${coordinates.size} resolved dependencies in $output")
    }
}

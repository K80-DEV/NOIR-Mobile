plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    // Build-time bytecode fix for the Android 15 removeFirst()/removeLast() crash (see build-logic).
    id("buildlogic.removefirstlast-fix")
}

import java.util.Properties
import java.util.zip.ZipFile

val keystoreProperties = Properties()
val keystorePropertiesFile = rootProject.file("local.properties")
if (keystorePropertiesFile.exists()) {
    keystoreProperties.load(keystorePropertiesFile.reader())
}

android {
    namespace = "com.newoether.agora"
    testOptions.unitTests.isIncludeAndroidResources = true
    // Robolectric installs Conscrypt as the first security provider for the whole test JVM;
    // on JDK 17+ its TLS server needs reflective access to java.net (InetAddress.holder).
    testOptions.unitTests.all {
        it.jvmArgs("--add-opens=java.base/java.net=ALL-UNNAMED")
        // Reuse each worker for a bounded batch instead of restarting it for every class.
        it.forkEvery = 16
        it.maxParallelForks = 4
        it.maxHeapSize = "1g"
    }
    compileSdk {
        version = release(36)
    }

    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "dev.k80.noir.android"
        minSdk = 26
        targetSdk = 36
        // NOIR's own version. The Agora version it is based on is AGORA_BASE_VERSION in SettingsAboutPage.kt.
        // Raise versionCode with every release, or Android refuses to install it over the last one.
        versionCode = 17
        versionName = "0.8.7.3"


        ndk {
            abiFilters += listOf("arm64-v8a")
        }

        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++17"
                arguments += listOf("-DANDROID_STL=c++_shared")
                // NPU support, only for builds you keep to yourself. See docs/en/local-model.md.
                providers.gradleProperty("hexagonSdk").orNull?.let { arguments += "-DHEXAGON_SDK_ROOT=$it" }
                targets += listOf("agora_llama", "agora_proot")
            }
        }
    }

    signingConfigs {
        create("release") {
            storeFile = file(keystoreProperties.getProperty("storeFile", "."))
            storePassword = keystoreProperties.getProperty("storePassword", "")
            keyAlias = keystoreProperties.getProperty("keyAlias", "")
            keyPassword = keystoreProperties.getProperty("keyPassword", "")
        }
    }

    val hasKeystore = keystoreProperties.getProperty("storeFile", ".").let { it != "." }
    val releaseSigning = if (hasKeystore) signingConfigs.getByName("release") else signingConfigs.getByName("debug")

    buildTypes {
        debug {
            applicationIdSuffix = ".screenshots"
            versionNameSuffix = "-screenshots"
            ndk {
                abiFilters.clear()
                abiFilters += listOf("x86_64", "arm64-v8a")
            }
        }
        release {
            signingConfig = releaseSigning
            // R8 shrinks and optimizes release code; keep rules live in proguard-rules.pro.
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    flavorDimensions += "store"
    productFlavors {
        create("play") {
            dimension = "store"
        }
        create("fdroid") {
            dimension = "store"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
    buildFeatures {
        compose = true
        aidl = true
    }
    // The app switches locales at runtime without Play Feature Delivery. Keep every
    // packaged translation available instead of letting App Bundles split languages.
    bundle {
        language {
            enableSplit = false
        }
    }

    // Extract .so files to disk for ProcessBuilder exec (Kai approach)
    @Suppress("UnstableApiUsage")
    packaging {
        jniLibs {
            useLegacyPackaging = true
            // The upstream sherpa-onnx static-link AAR ships a stray x86 libonnxruntime.so that
            // collides with onnxruntime-android during merge (relevant for local development,
            // which uses the prebuilt AAR via .github/fetch-sherpa-aar.sh; the release build's
            // source-built AAR from .github/build-sherpa-aar.sh contains no libonnxruntime.so).
            // Agora only packages arm64-v8a (release) and x86_64 (debug).
            excludes += "lib/x86/libonnxruntime.so"
            // An empty stand-in for linking. Packaged, it would hide the phone's real GPU driver.
            excludes += "**/libOpenCL.so"
            // These run on the NPU, not on the CPU. Android's tools must leave them alone.
            keepDebugSymbols += "**/libggml-htp-*.so"
        }
        resources {
            // bcprov, bcutil and bcpkix each ship the same BouncyCastle (MIT) license text.
            pickFirsts += "META-INF/LICENSE.md"
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            // The NPU part needs a newer CMake than the one Android uses by default.
            if (providers.gradleProperty("hexagonSdk").isPresent) version = "3.22.2+"
        }
    }
}

// Proot binaries (libproot_exec.so, libproot_loader.so, libtalloc.so) are
// built via GNUmakefile (see .build-proot/) and placed directly in jniLibs.
// No CMake target is needed — the binaries are manually managed prebuilts.
// talloc is built with SONAME=libtalloc.so (no version) so AGP packaging works.

tasks.register<Copy>("copyPlayApk") {
    from("build/outputs/apk/play/release")
    into("release")
    include("*.apk")
}

tasks.register<Copy>("copyFdroidApk") {
    from("build/outputs/apk/fdroid/release")
    into("release")
    include("*.apk")
}

tasks.register<Copy>("copyPlayBundle") {
    from("build/outputs/bundle/playRelease")
    into("release")
    include("*.aab")
}

/** Puts the manual's pages into the app, so that help opens offline. */
abstract class ManualAssetsTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val pages: ConfigurableFileCollection

    @get:Internal
    abstract val docs: DirectoryProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun run() {
        val target = output.get().asFile
        target.deleteRecursively()
        val root = docs.get().asFile
        pages.files.forEach { it.copyTo(target.resolve("manual/" + it.relativeTo(root).invariantSeparatorsPath)) }
    }
}

val manualAssets = tasks.register<ManualAssetsTask>("manualAssets") {
    docs.set(rootProject.layout.projectDirectory.dir("docs"))
    pages.from(rootProject.fileTree("docs") { include("*/*.md") })
}

/**
 * Speech for `.litertlm` models. MediaPipe reports its use to Google, with no way to turn that off. So its
 * address is replaced by one on the phone itself that nobody listens on. Nothing else in the library changes.
 */
abstract class QuietMediaPipeTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val archives: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val classes: DirectoryProperty

    @get:OutputDirectory
    abstract val libraries: DirectoryProperty

    @get:OutputDirectory
    abstract val notices: DirectoryProperty

    @TaskAction
    fun run() {
        listOf(classes, libraries, notices).forEach { it.get().asFile.deleteRecursively() }
        archives.files.forEach { archive ->
            val name = archive.name.substringBeforeLast('-')
            ZipFile(archive).use { zip ->
                fun read(path: String) = zip.getInputStream(zip.getEntry(path)).use { it.readBytes() }
                fun write(target: File, bytes: ByteArray) {
                    target.parentFile.mkdirs()
                    target.writeBytes(bytes)
                }
                write(classes.get().file("$name.jar").asFile, read("classes.jar"))
                if (name == "tasks-audio") {
                    val library = "libmediapipe_tasks_audio_jni.so"
                    for (abi in listOf("arm64-v8a", "x86_64")) {
                        write(libraries.get().file("$abi/$library").asFile, silence(read("jni/$abi/$library")))
                    }
                    write(notices.get().file("licenses/mediapipe-NOTICE.txt").asFile, read("META-INF/NOTICE"))
                }
            }
        }
    }

    private fun silence(library: ByteArray): ByteArray {
        val address = "https://play.googleapis.com/log".toByteArray()
        val nowhere = "https://localhost:9/aaaaaaaaaaa".toByteArray()
        check(address.size == nowhere.size)
        val found = (0..library.size - address.size).filter { start ->
            library[start] == address[0] && address.indices.all { library[start + it] == address[it] }
        }
        check(found.size == 1) { "Expected one reporting address in MediaPipe, found ${found.size}. Check the new version." }
        nowhere.copyInto(library, found.single())
        return library
    }
}

val mediaPipe: Configuration by configurations.creating {
    isTransitive = false
    isCanBeConsumed = false
}

val quietMediaPipe = tasks.register<QuietMediaPipeTask>("quietMediaPipe") {
    archives.from(mediaPipe)
    classes.set(layout.buildDirectory.dir("generated/mediapipe/classes"))
}

androidComponents.onVariants { variant ->
    variant.sources.jniLibs?.addGeneratedSourceDirectory(quietMediaPipe, QuietMediaPipeTask::libraries)
    variant.sources.assets?.addGeneratedSourceDirectory(quietMediaPipe, QuietMediaPipeTask::notices)
    variant.sources.assets?.addGeneratedSourceDirectory(manualAssets, ManualAssetsTask::output)
}

afterEvaluate {
    tasks.named("assemblePlayRelease") {
        finalizedBy("copyPlayApk")
    }
    tasks.named("assembleFdroidRelease") {
        finalizedBy("copyFdroidApk")
    }
    tasks.named("bundlePlayRelease") {
        finalizedBy("copyPlayBundle")
    }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:contracts"))
    implementation(project(":core:presentation"))
    implementation(project(":data:database"))
    implementation(project(":provider:cloud"))
    // On-device speech recognition. Prebuilt, git-ignored like jniLibs. The release APK build
    // compiles this AAR from the pinned sherpa-onnx commit via .github/build-sherpa-aar.sh
    // (dynamically linked against the onnxruntime-android dependency below); local development
    // and unit tests fetch the upstream prebuilt AAR via .github/fetch-sherpa-aar.sh.
    implementation(files("libs/sherpa-onnx-2.0.3.aar"))
    // On-device Smart Turn v3.2 endpoint detection (1.24.4+ avoids Snapdragon SME SIGILL crashes).
    implementation(libs.onnxruntime.android)
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:6.1")
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.window)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation("androidx.compose.foundation:foundation")
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.compose.markdown)
    implementation(libs.jetbrains.markdown)
    implementation(libs.coil.compose)
    implementation(libs.jlatexmath.android)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.media3.transformer)
    implementation(libs.media3.effect)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation("com.google.zxing:core:3.5.3")
    implementation(libs.okhttp)
    // Push messages through a provider that the user picks. Apache License 2.0.
    implementation(libs.unifiedpush) {
        // The connector's Tink drags desktop protobuf-java onto the classpath;
        // Android wants the javalite MediaPipe already brings. One protobuf on
        // the classpath or the duplicate-class check fails the release build.
        exclude(group = "com.google.protobuf", module = "protobuf-java")
    }
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.21.0") {
        // Match the Tensor dispatch shim with the full LiteRT runtime from the patch.
        exclude(group = "com.google.ai.edge.litert", module = "litert-ynnpack")
    }
    implementation("com.google.ai.edge.litert:litert:2.5.0")
    mediaPipe("com.google.mediapipe:tasks-audio:1.5.0@aar")
    mediaPipe("com.google.mediapipe:tasks-core:1.5.0@aar")
    implementation(files(
        quietMediaPipe.flatMap { it.classes.file("tasks-audio.jar") },
        quietMediaPipe.flatMap { it.classes.file("tasks-core.jar") },
    ))
    // MediaPipe's own dependencies.
    implementation("com.google.protobuf:protobuf-javalite:4.26.1")
    implementation("com.google.guava:guava:33.3.1-android")
    implementation(libs.material.color.utilities)
    implementation(libs.lottie.compose)
    implementation(libs.work.runtime.ktx)
    implementation(libs.jsch)
    implementation(libs.commons.compress)
    // WebUI server (stage 2): embedded HTTP with the pure-Kotlin CIO engine.
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.cio)
    implementation(libs.ktor.server.websockets)
    // Builds the WebUI's self-signed TLS certificate.
    implementation(libs.bouncycastle.pkix)
    testImplementation(libs.ktor.server.test.host)
    debugImplementation(libs.androidx.compose.ui.tooling)

    // Unit tests
    testImplementation("junit:junit:4.13.2")
    testImplementation("io.mockk:mockk:1.13.12")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation("androidx.arch.core:core-testing:2.2.0")
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

tasks.whenTaskAdded {
    if (name.contains("ArtProfile") || name.contains("BaselineProfile") || name.contains("baselineProfile")) {
        enabled = false
    }
    if (name.contains("StripDebugSymbols") || name.contains("MergeNativeDebugMetadata")) {
        enabled = false
    }
}

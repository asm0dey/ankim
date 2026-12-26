plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

val rustDir = rootProject.layout.projectDirectory.dir("rust/ankim-fsrs")

// Both Rust tasks always run: cargo itself decides, in well under a second, whether anything changed.
val buildRustHost =
    tasks.register<Exec>("buildRustHost") {
        description = "Builds the FSRS library for this machine, for JVM unit tests."
        workingDir(rustDir)
        commandLine("cargo", "build", "--release", "--locked")
        outputs.file(rustDir.file("target/release/${System.mapLibraryName("ankim_fsrs")}"))
        outputs.upToDateWhen { false }
    }

abstract class BuildRustAndroid : Exec() {
    @get:OutputDirectory
    abstract val jniLibs: DirectoryProperty

    @get:Internal
    abstract val ndk: DirectoryProperty

    override fun exec() {
        environment("ANDROID_NDK_HOME", ndk.get().asFile.path)
        args("--output-dir", jniLibs.get().asFile.path, "build", "--release", "--locked")
        super.exec()
    }
}

val buildRustAndroid =
    tasks.register<BuildRustAndroid>("buildRustAndroid") {
        description = "Builds the FSRS library for every Android ABI the app ships."
        workingDir(rustDir)
        ndk.set(androidComponents.sdkComponents.ndkDirectory)
        val abis =
            android.defaultConfig.ndk.abiFilters
                .flatMap { listOf("--target", it) }
        commandLine(listOf("cargo", "ndk") + abis + listOf("--platform", "${android.defaultConfig.minSdk}"))
        outputs.upToDateWhen { false }
    }

android {
    namespace = "io.github.asm0dey.ankim"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    ndkVersion = libs.versions.ndk.get()

    defaultConfig {
        applicationId = "io.github.asm0dey.ankim"
        minSdk = 26
        targetSdk = 37
        versionCode = 4
        versionName = "0.3.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    buildTypes {
        debug {
            // Installs beside the app the user studies with: connected tests uninstall what they tested.
            applicationIdSuffix = ".debug"
        }
        release {
            // Not signed here: README.md says how.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
    }

    // The deck files that the unit tests read.
    sourceSets.getByName("androidTest").resources.directories += "src/test/resources"

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.useJUnitPlatform()
                // No more than a phone gives an app, so that reading a big deck in one piece fails here.
                it.maxHeapSize = "256m"
                // Robolectric's Android 17 (SDK 37) sandbox reaches into jdk.internal.access.
                it.jvmArgs("--add-exports=java.base/jdk.internal.access=ALL-UNNAMED")
                it.inputs.files(buildRustHost)
                it.systemProperty("java.library.path", rustDir.dir("target/release").asFile.path)
                // A JVM loads a native library into one class loader only, so Robolectric must share the Fsrs classes.
                it.systemProperty("org.robolectric.packagesToNotAcquire", "io.github.asm0dey.ankim.fsrs.")
            }
        }
    }
}

abstract class CopyNotice : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val notice: RegularFileProperty

    @get:OutputDirectory
    abstract val assets: DirectoryProperty

    @TaskAction
    fun copy() {
        notice.get().asFile.copyTo(assets.file("NOTICE").get().asFile, overwrite = true)
    }
}

val copyNotice =
    tasks.register<CopyNotice>("copyNotice") {
        description = "Puts the notices of the libraries where the app can show them."
        notice.set(rootProject.layout.projectDirectory.file("NOTICE"))
    }

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(copyNotice, CopyNotice::assets)
        variant.sources.jniLibs?.addGeneratedSourceDirectory(buildRustAndroid, BuildRustAndroid::jniLibs)
    }
    // MigrationTestHelper reads the exported schemas as assets, and Robolectric serves only the main variant's
    // merged assets, so the debug build (never release) carries them.
    onVariants(selector().withBuildType("debug")) { variant ->
        variant.sources.assets?.addStaticSourceDirectory("$projectDir/schemas")
    }
}

// Room writes each schema version here (committed), for migration tests once the schema changes.
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    debugImplementation(libs.compose.ui.test.manifest)
    implementation(libs.androidx.room.runtime)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.work.runtime)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.kotlinx.serialization.protobuf)
    // The AAR has the native library for Android, the plain JAR has it for this computer.
    implementation(variantOf(libs.zstd.jni) { artifactType("aar") })
    testImplementation(libs.zstd.jni)

    testImplementation(libs.kotest.runner.junit6)
    testImplementation(libs.kotest.assertions.core)
    testImplementation(libs.junit4)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.androidx.test.espresso.core)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.androidx.work.testing)
    testRuntimeOnly(libs.junit.vintage.engine)
    testRuntimeOnly(libs.junit.platform.launcher)

    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.kotest.assertions.core)
}

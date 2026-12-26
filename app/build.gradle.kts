plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "io.github.hoford.siegeweave.app"
    compileSdk =
        libs.versions.compileSdk
            .get()
            .toInt()

    defaultConfig {
        applicationId = "io.github.hoford.siegeweave"
        minSdk =
            libs.versions.minSdk
                .get()
                .toInt()
        targetSdk =
            libs.versions.targetSdk
                .get()
                .toInt()
        versionCode = 9
        versionName = "0.0.1"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildTypes {
        // A locally signed playtest. Keep the original installation and campaign saves separate.
        create("forge") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".forge"
            versionNameSuffix = "-forge.4.5"
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
            matchingFallbacks += "debug"
        }
        release {
            // R8 strips the unused parts of the libraries, which are most of the code in the APK.
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    lint {
        abortOnError = true
    }
}

// libGDX ships its native code as jars of .so files, one per ABI. Unpack them where the APK build looks for them.
val gdxNatives: Configuration by configurations.creating
val gdxAbis = listOf("arm64-v8a", "armeabi-v7a", "x86_64")
val gdxNativesDir = layout.buildDirectory.dir("gdx-natives")

val unpackGdxNatives =
    tasks.register<Sync>("unpackGdxNatives") {
        description = "Unpacks libGDX's native libraries for packaging into the APK."
        gdxAbis.forEach { abi ->
            from(gdxNatives.filter { it.name.endsWith("natives-$abi.jar") }.map { zipTree(it) }) {
                include("*.so")
                into(abi)
            }
        }
        into(gdxNativesDir)
    }

android.sourceSets["main"].jniLibs.srcDir("build/gdx-natives")
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("JniLibFolders") }.configureEach {
    dependsOn(unpackGdxNatives)
}

// The animated art documents (assets/rc, built by assets/tools/build_art.py) ship as assets under art/, and the
// sound effects (assets/sfx, made by assets/tools/gen_sfx.py) under sfx/.
val artAssetsDir = layout.buildDirectory.dir("art-assets")
val copyArt =
    tasks.register<Sync>("copyArt") {
        from(rootProject.layout.projectDirectory.dir("assets/rc")) {
            include("*.rc")
            into("art")
        }
        from(rootProject.layout.projectDirectory.dir("assets/sfx")) {
            include("*.wav")
            into("sfx")
        }
        into(artAssetsDir)
    }
android.sourceSets["main"].assets.srcDir("build/art-assets")
tasks
    .matching { (it.name.startsWith("merge") && it.name.endsWith("Assets")) || it.name.contains("int") }
    .configureEach { dependsOn(copyArt) }

dependencies {
    implementation(libs.gdx.backend.android)
    debugImplementation(libs.remote.core)
    debugImplementation(libs.remote.player.core)
    debugImplementation(libs.remote.player.view)
    gdxAbis.forEach { gdxNatives(variantOf(libs.gdx.platform) { classifier("natives-$it") }) }

    implementation(project(":sim"))
    implementation(project(":content"))
    implementation(project(":ai"))
    implementation(project(":net"))
    implementation(project(":render"))
    implementation(project(":ui-rc"))

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(kotlin("test-junit5"))
    testRuntimeOnly(libs.junit.launcher)
}

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The key of the build that gets installed. It is not in this repository, and it only comes from the environment.
// With -PvmdroidUnsigned=true the release build is unsigned and nothing here reads the key. The App workflow builds
// that way, because plugins and dependencies run in this process. Its other job signs, without any of them.
val unsignedRelease = providers.gradleProperty("vmdroidUnsigned").orNull == "true"
val releaseKeyNames = listOf("VMDROID_KEYSTORE", "VMDROID_KEYSTORE_PASSWORD", "VMDROID_KEY_ALIAS")
val releaseKey = if (unsignedRelease) emptyMap() else releaseKeyNames.associateWith { providers.environmentVariable(it).orNull.orEmpty() }
val missingReleaseKeyNames = releaseKey.filterValues { it.isEmpty() }.keys.toList()

// The commit the APK is built from, for the first line of the app's Log. "+" says that tracked files differ from it.
// "unknown" without git, or outside a checkout: a repository further up must not count.
fun git(vararg arguments: String): String? = runCatching {
    val run = providers.exec {
        workingDir = rootDir
        commandLine("git", "--no-optional-locks", *arguments)
        isIgnoreExitValue = true
    }
    run.standardOutput.asText.get().trim().takeIf { run.result.get().exitValue == 0 }
}.getOrNull()

fun buildCommit(): String {
    if (!rootDir.resolve(".git").exists()) return "unknown"
    val commit = git("rev-parse", "--short=7", "HEAD")?.take(7) ?: return "unknown"
    val changes = git("status", "--porcelain", "--untracked-files=no") ?: return "unknown"
    return if (changes.isEmpty()) commit else "$commit+"
}

android {
    namespace = "dev.silas.vmdroid"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.silas.vmdroid"
        minSdk = 36
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        buildConfigField("String", "COMMIT", "\"${buildCommit()}\"")
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    signingConfigs {
        // Committed, so everyone has it. It signs only the debug build, which has an application id of its
        // own and so cannot be installed over the release build.
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        if (!unsignedRelease && missingReleaseKeyNames.isEmpty()) {
            create("release") {
                storeFile = file(releaseKey.getValue("VMDROID_KEYSTORE"))
                storePassword = releaseKey.getValue("VMDROID_KEYSTORE_PASSWORD")
                keyAlias = releaseKey.getValue("VMDROID_KEY_ALIAS")
                keyPassword = releaseKey.getValue("VMDROID_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        // For development. It is called "VM Droid (debug)", see src/debug/res.
        debug {
            applicationIdSuffix = ".debug"
        }
        // The build that gets installed.
        release {
            isDebuggable = false
            // No R8 yet: there are no keep rules for the WebRTC AAR, whose native code calls Java by name.
            isMinifyEnabled = false
            isShrinkResources = false
            // Without the key this stays empty, and requireReleaseKey stops the build, unless it was asked to be unsigned.
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
        allWarningsAsErrors = true
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }
    lint {
        textReport = true
        textOutput = file("build/reports/lint.txt")
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources {
            // Every Netty jar, and BouncyCastle, bring their own copy of these.
            excludes += "META-INF/INDEX.LIST"
            excludes += "META-INF/io.netty.versions.properties"
            excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
            excludes += "META-INF/LICENSE.md"
            excludes += "META-INF/NOTICE.md"
        }
    }
}

// The page the phone serves: web/ bundled into the assets (git-ignored), for every build of the app.
val buildWeb by tasks.registering(Exec::class) {
    val web = rootProject.layout.projectDirectory.dir("web")
    workingDir = web.asFile
    commandLine("sh", "-c", "npm ci --no-audit --no-fund && npm run build")
    // test/ too: the build type-checks it.
    inputs.dir(web.dir("src"))
    inputs.dir(web.dir("test"))
    inputs.files(web.file("package.json"), web.file("package-lock.json"), web.file("tsconfig.json"), web.file("build.mjs"))
    outputs.dir(layout.projectDirectory.dir("src/main/assets/web"))
}
tasks.named("preBuild") { dependsOn(buildWeb) }

// Never an unsigned release build that nobody asked for, nor one with the debug key. Tests and lint need no key.
val requireReleaseKey by tasks.registering {
    val names = releaseKeyNames
    val missing = missingReleaseKeyNames
    val unsigned = unsignedRelease
    doLast {
        if (unsigned) logger.lifecycle("vmdroidUnsigned: this release APK is unsigned and cannot be installed.")
        if (missing.isNotEmpty()) {
            throw GradleException(
                "A release build needs the signing key. Set the environment variables ${names.joinToString()}. " +
                    "Missing: ${missing.joinToString()}. To build without the key, use assembleDebug.",
            )
        }
    }
}
val signedPackages = setOf("packageRelease", "packageReleaseBundle", "signReleaseBundle")
tasks.matching { it.name in signedPackages }.configureEach { dependsOn(requireReleaseKey) }
// Says so before anything is compiled.
tasks.matching { it.name == "preBuild" || it.name == "buildWeb" }.configureEach { mustRunAfter(requireReleaseKey) }

// NIO only: Netty's native transports would add .so files to the APK, and none of them is needed.
configurations.all {
    exclude(group = "io.netty", module = "netty-transport-native-epoll")
    exclude(group = "io.netty", module = "netty-transport-native-kqueue")
    exclude(group = "io.netty", module = "netty-transport-native-io_uring")
    // Coloured console logs for Ktor, with native libraries for desktop systems as resources.
    exclude(group = "org.fusesource.jansi", module = "jansi")
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.05.01"))
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.biometric:biometric:1.1.0")
    // biometric asks for 1.2.5 only, too old for the activity result API.
    implementation("androidx.fragment:fragment:1.8.6")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("io.ktor:ktor-server-core:3.2.3")
    implementation("io.ktor:ktor-server-netty:3.2.3")
    implementation("io.ktor:ktor-server-websockets:3.2.3")
    // Ktor asks for an older Netty, without the fixes for its HTTP and TLS handling made since.
    implementation(platform("io.netty:netty-bom:4.2.22.Final"))
    // The Java halves of the excluded native transports: Ktor asks them whether they are available.
    implementation("io.netty:netty-transport-classes-epoll")
    implementation("io.netty:netty-transport-classes-kqueue")
    implementation("org.bouncycastle:bcpkix-jdk18on:1.87")
    // The screen and input to the browser: libwebrtc, whose video encoders are the phone's own.
    implementation("io.github.webrtc-sdk:android:150.7871.10")
    testImplementation("junit:junit:4.13.2")
    // Android's own copy is only a stub in unit tests.
    testImplementation("org.json:json:20250517")
    testImplementation("io.ktor:ktor-server-test-host:3.2.3")
    testImplementation("io.ktor:ktor-client-websockets:3.2.3")
}

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.play.publisher)
}

// Firebase's plugin is applied only when app/google-services.json is present:
// CI and fresh clones carry none, so without this guard the build would fail.
// Without it Tellyport builds cleanly with cloud sync dormant.
if (file("google-services.json").exists()) {
    apply(plugin = libs.plugins.google.services.get().pluginId)
} else {
    logger.lifecycle("tellyport: app/google-services.json not found; building with Firebase sync dormant.")
}

fun gitOutput(vararg args: String, fallback: String): String {
    val command = "git ${args.joinToString(" ")}"
    return try {
        val execOutput = providers.exec {
            commandLine("git", *args)
            isIgnoreExitValue = true
        }
        val exitValue = execOutput.result.get().exitValue
        val output = execOutput.standardOutput.asText.get().trim()
        when {
            exitValue != 0 -> {
                logger.warn("Version derivation: `$command` exited $exitValue; using \"$fallback\".")
                fallback
            }
            output.isEmpty() -> {
                logger.warn("Version derivation: `$command` produced no output; using \"$fallback\".")
                fallback
            }
            else -> output
        }
    } catch (e: Exception) {
        logger.warn("Version derivation: `$command` failed (${e.javaClass.simpleName}: ${e.message}); using \"$fallback\".")
        fallback
    }
}

// Monotonic versionCode as long as main only moves forward; Play rejects an AAB
// whose versionCode is <= the highest already uploaded. CI checks out with
// fetch-depth: 0 and `checkReleaseVersionDerivation` refuses to build a release
// when the clone is shallow or git history cannot be read.
val versionProblems = mutableListOf<String>()

val shallowAnswer: String = gitOutput("rev-parse", "--is-shallow-repository", fallback = "unknown")
val isShallowClone: Boolean = shallowAnswer == "true"
if (shallowAnswer != "true" && shallowAnswer != "false") {
    versionProblems += "whether the clone is shallow could not be determined (git answered " +
        "\"$shallowAnswer\"), so the commit count cannot be trusted as complete"
}

val gitCommitCount: Int = gitOutput("rev-list", "--count", "HEAD", fallback = "").let { count ->
    val parsed = count.toIntOrNull()
    when {
        parsed == null -> {
            if (count.isNotEmpty()) {
                logger.warn("Version derivation: commit count \"$count\" is not a number; using 1.")
            }
            versionProblems += "the commit count could not be read from git, so versionCode fell back to 1"
            1
        }
        isShallowClone -> {
            logger.warn(
                "Version derivation: shallow clone — the commit count ($parsed) is truncated, so " +
                    "this build's versionCode is NOT monotonic and must not be published. " +
                    "Run `git fetch --unshallow` for a publishable build."
            )
            versionProblems += "the clone is shallow, so the commit count ($parsed) is truncated " +
                "and the versionCode is not monotonic (run `git fetch --unshallow`)"
            parsed
        }
        else -> parsed
    }
}
val gitShortSha: String = gitOutput("rev-parse", "--short", "HEAD", fallback = "unknown").also {
    if (it == "unknown") {
        versionProblems += "the commit hash could not be read, so the versionName names no commit"
    }
}

// CI's unit test and lint runs set -PtellyportFixedVersion (via
// ORG_GRADLE_PROJECT_tellyportFixedVersion) so per-commit manifest versions don't
// bust the Gradle build cache. Release packaging refuses to run with it set.
val fixedTestVersion: Boolean = providers.gradleProperty("tellyportFixedVersion").isPresent

val buildBranch: String = (
    providers.environmentVariable("GITHUB_HEAD_REF").orNull?.ifEmpty { null }
        ?: providers.environmentVariable("GITHUB_REF_NAME").orNull?.ifEmpty { null }
        ?: gitOutput("rev-parse", "--abbrev-ref", "HEAD", fallback = "unknown")
    ).replace(Regex("[^A-Za-z0-9._/-]"), "-").take(30)

fun releaseKeystoreEnv(name: String): String? =
    providers.environmentVariable(name).orNull?.takeIf { it.isNotBlank() }

val releaseKeystorePath = releaseKeystoreEnv("RELEASE_KEYSTORE_FILE")
val releaseKeystorePassword = releaseKeystoreEnv("RELEASE_KEYSTORE_PASSWORD")
val releaseKeyAlias = releaseKeystoreEnv("RELEASE_KEY_ALIAS")
val releaseKeyPassword = releaseKeystoreEnv("RELEASE_KEY_PASSWORD")

val anyReleaseKeystoreVarSet = releaseKeystorePath != null || releaseKeystorePassword != null ||
    releaseKeyAlias != null || releaseKeyPassword != null
val releaseSigningConfigured = releaseKeystorePath != null && releaseKeystorePassword != null &&
    releaseKeyAlias != null && releaseKeyPassword != null

val checkReleaseVersionDerivation = tasks.register("checkReleaseVersionDerivation") {
    description = "Fails a release build whose version was not derived from real git history."
    val problems = versionProblems.toList()
    doLast {
        if (problems.isNotEmpty()) {
            throw GradleException(
                "Refusing to build a release with an underived version: " +
                    problems.joinToString("; ") +
                    ". A fallback versionCode is either a rejected Play upload or a phantom " +
                    "downgrade on a tester's device, and a warning is not where anyone would find it."
            )
        }
    }
}
tasks.configureEach {
    if (name.startsWith("pre") && name.endsWith("ReleaseBuild")) {
        dependsOn(checkReleaseVersionDerivation)
    }
}

val checkReleaseNotFixedVersion = tasks.register("checkReleaseNotFixedVersion") {
    description = "Fails a release package built with -PtellyportFixedVersion."
    val fixed = fixedTestVersion
    doLast {
        check(!fixed) {
            "A release build can't be packaged with -PtellyportFixedVersion: its versionCode is a placeholder."
        }
    }
}
tasks.matching {
    it.name == "packageRelease" || it.name == "packageReleaseBundle" || it.name == "bundleRelease"
}.configureEach {
    dependsOn(checkReleaseNotFixedVersion)
}

val verifyReleaseR8Keep = tasks.register("verifyReleaseR8Keep") {
    description = "Verifies R8 release mapping keeps Shizuku AIDL/UserService and kotlinx.serialization serializers."
    dependsOn(tasks.matching { it.name == "minifyReleaseWithR8" || it.name == "mergeReleaseComposeMapping" })
    val mappingFile = layout.buildDirectory.file("outputs/mapping/release/mapping.txt")
    inputs.file(mappingFile)
    doLast {
        val file = mappingFile.get().asFile
        check(file.exists()) { "R8 mapping file not found: ${file.path}" }
        val keptClasses = file.useLines { lines ->
            lines.filter { !it.startsWith(" ") && !it.startsWith("#") && " -> " in it }
                .mapNotNull { line ->
                    val parts = line.removeSuffix(":").split(" -> ")
                    if (parts.size == 2 && parts[0] == parts[1]) parts[0] else null
                }
                .toHashSet()
        }
        val required = listOf(
            "tv.tellyport.shizuku.ForceStopUserService",
            "tv.tellyport.shizuku.IForceStopService",
            "tv.tellyport.shizuku.IForceStopService\$Stub",
            "tv.tellyport.data.ProfileStore\$\$serializer",
            "tv.tellyport.data.RegionalProfile\$\$serializer",
            "tv.tellyport.vpn.MullvadRelayList\$\$serializer",
            "tv.tellyport.vpn.NordVpnRelayList\$\$serializer",
            "tv.tellyport.update.GitHubReleaseDto\$\$serializer"
        )
        val missing = required.filterNot { it in keptClasses }
        check(missing.isEmpty()) {
            "R8 stripped or obfuscated required classes in release build: ${missing.joinToString(", ")}"
        }
    }
}
tasks.matching { it.name == "assembleRelease" || it.name == "bundleRelease" }.configureEach {
    dependsOn(verifyReleaseR8Keep)
}

androidComponents {
    onVariants(selector().withBuildType("debug")) { variant ->
        if (!fixedTestVersion) {
            val name = "$gitCommitCount-debug+$buildBranch@$gitShortSha"
            variant.outputs.forEach { it.versionName.set(name) }
        }
    }
}

android {
    namespace = "tv.tellyport"
    // 37.1: androidx core 1.19 and lifecycle 2.11 require the 37.1 minor API level.
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "tv.tellyport"
        minSdk = 28
        targetSdk = 36
        versionCode = if (fixedTestVersion) 1 else gitCommitCount
        versionName = if (fixedTestVersion) "test" else "$gitCommitCount+$gitShortSha"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    signingConfigs {
        create("release") {
            if (anyReleaseKeystoreVarSet && !releaseSigningConfigured) {
                error(
                    "Partial release-keystore configuration. Set all of RELEASE_KEYSTORE_FILE, " +
                        "RELEASE_KEYSTORE_PASSWORD, RELEASE_KEY_ALIAS, RELEASE_KEY_PASSWORD — or none, " +
                        "to build unsigned. With none set, assembleRelease and bundleRelease succeed " +
                        "and emit an unsigned artifact, which Play will reject on upload."
                )
            }

            if (releaseSigningConfigured) {
                val keystore = file(releaseKeystorePath!!)
                check(keystore.exists()) {
                    "RELEASE_KEYSTORE_FILE is set but does not exist: ${keystore.path}"
                }
                storeFile = keystore
                storePassword = releaseKeystorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (releaseSigningConfigured) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
        aidl = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
            all {
                // Split Robolectric classes across forks without starving the Gradle daemon's memory.
                it.maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceAtLeast(1)
                it.systemProperty(
                    "robolectric.dependency.repo.url",
                    "https://maven-central.storage-download.googleapis.com/maven2"
                )
                it.systemProperty("robolectric.dependency.repo.id", "google-maven-central")
                // Robolectric's native graphics read FileDescriptor internals on JDK 17+.
                it.jvmArgs("--add-exports=java.base/jdk.internal.access=ALL-UNNAMED")
                // Screenshot tests write PNGs only when asked: -Proborazzi.test.record=true.
                if (project.hasProperty("roborazzi.test.record")) {
                    it.systemProperty("roborazzi.test.record", "true")
                    it.outputs.upToDateWhen { false }
                }
            }
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.aar"))))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidlog.logging.android)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.tv.material)

    implementation(libs.androidx.datastore)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services.auth)
    implementation(libs.androidx.fragment)
    implementation(libs.googleid)
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.auth)
    implementation(libs.firebase.firestore)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    implementation(libs.zxing.core)
    implementation(libs.wireguard.tunnel)

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.androidx.test.core)
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

play {
    // Authenticate via the ANDROID_PUBLISHER_CREDENTIALS environment variable
    // (populated from secrets.PLAY_SERVICE_ACCOUNT_JSON in publish-play-listing.yml).
    track.set("internal")
}

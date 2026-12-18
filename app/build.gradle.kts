import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) {
        file.inputStream().use { load(it) }
    }
}

fun resolveConfigProp(key: String, defaultValue: String = ""): String {
    val fromGradle = project.findProperty(key)?.toString()?.trim().orEmpty()
    if (fromGradle.isNotEmpty()) return fromGradle
    val fromLocal = localProps.getProperty(key)?.trim().orEmpty()
    if (fromLocal.isNotEmpty()) return fromLocal
    val fromEnv = System.getenv(key)?.trim().orEmpty()
    return fromEnv.ifEmpty { defaultValue }
}


fun resolveUpdateRepoOwner(): String {
    val configured = resolveConfigProp("UPDATE_REPO_OWNER")
    if (configured.isNotEmpty()) return configured
    val ghOwner = System.getenv("GITHUB_REPOSITORY_OWNER")?.trim().orEmpty()
    if (ghOwner.isNotEmpty()) return ghOwner
    val ghRepo = System.getenv("GITHUB_REPOSITORY")?.trim().orEmpty()
    return ghRepo.substringBefore('/', "").trim()
}

fun resolveUpdateRepoName(): String {
    val configured = resolveConfigProp("UPDATE_REPO_NAME")
    if (configured.isNotEmpty()) return configured
    val ghRepo = System.getenv("GITHUB_REPOSITORY")?.trim().orEmpty()
    val fromGh = ghRepo.substringAfter('/', "").trim()
    return fromGh.ifEmpty { "VelvetTV" }
}

fun escapeBuildConfigString(value: String): String {
    val escaped = value
        .replace("\r", "")
        .replace("\n", "")
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
    return "\"$escaped\""
}

val resolvedKeystorePath = resolveConfigProp("KEYSTORE_FILE")
val resolvedKeystorePassword = resolveConfigProp("KEYSTORE_PASSWORD")
val resolvedKeyAlias = resolveConfigProp("KEY_ALIAS")
val resolvedKeyPassword = resolveConfigProp("KEY_PASSWORD")
val resolvedKeystoreFile = resolvedKeystorePath.takeIf { it.isNotEmpty() }?.let { path ->
    rootProject.file(path).takeIf { it.exists() } ?: file(path)
}
val hasValidReleaseKeystore = resolvedKeystoreFile != null &&
    resolvedKeystoreFile.exists() &&
    resolvedKeystorePassword.isNotEmpty() &&
    resolvedKeyAlias.isNotEmpty() &&
    resolvedKeyPassword.isNotEmpty()
val requireReleaseSigning = resolveConfigProp("requireReleaseSigning", "false")
    .equals("true", ignoreCase = true)

android {
    namespace = "com.auratv.launcher"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.auratv.launcher"
        minSdk = 24
        targetSdk = 34
        versionCode = 22
        versionName = "5.2.3-jiostb"

        buildConfigField(
            "String",
            "UPDATE_REPO_OWNER",
            escapeBuildConfigString(resolveUpdateRepoOwner())
        )
        buildConfigField(
            "String",
            "UPDATE_REPO_NAME",
            escapeBuildConfigString(resolveUpdateRepoName())
        )
    }

    flavorDimensions += "distribution"
    productFlavors {
        create("standard") {
            dimension = "distribution"
            buildConfigField("boolean", "HAS_HOME_OVERRIDE", "false")
        }
        create("stbOverride") {
            dimension = "distribution"
            buildConfigField("boolean", "HAS_HOME_OVERRIDE", "true")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        create("release") {
            if (hasValidReleaseKeystore) {
                storeFile = resolvedKeystoreFile
                storePassword = resolvedKeystorePassword
                keyAlias = resolvedKeyAlias
                keyPassword = resolvedKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = if (hasValidReleaseKeystore) {
                signingConfigs.getByName("release")
            } else {
                if (!requireReleaseSigning) {
                    logger.warn("WARNING: Release signing credentials (KEYSTORE_FILE / KEYSTORE_PASSWORD / KEY_ALIAS / KEY_PASSWORD) are not fully configured in local.properties, Gradle properties, or environment; falling back to debug keystore. Set -PrequireReleaseSigning=true to enforce permanent signing.")
                }
                signingConfigs.getByName("debug")
            }
        }
        debug {
            applicationIdSuffix = ".debug"
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

gradle.taskGraph.whenReady {
    if (requireReleaseSigning && !hasValidReleaseKeystore) {
        val runsReleaseBuild = allTasks.any { task ->
            val name = task.name
            name.contains("Release", ignoreCase = false) &&
                (name.startsWith("assemble") || name.startsWith("bundle") || name.startsWith("package") || name.startsWith("validateSigning"))
        }
        if (runsReleaseBuild) {
            throw GradleException("Release signing credentials (KEYSTORE_FILE / KEYSTORE_PASSWORD / KEY_ALIAS / KEY_PASSWORD) are required when requireReleaseSigning=true.")
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

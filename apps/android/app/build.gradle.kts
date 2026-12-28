plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    sourceSets["main"].assets.srcDir("../../mobile/dist")
    namespace = "app.signown"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.signown"
        minSdk = 26
        targetSdk = 35
        versionCode = 5
        versionName = "0.2.3"

        // Configure your deployed Worker URL and Google Web OAuth Client ID via gradle.properties or CI env vars.
        val apiBaseUrl = (project.findProperty("SIGNOWN_API_BASE_URL")?.toString()?.takeIf { it.isNotBlank() }
            ?: System.getenv("SIGNOWN_API_BASE_URL")?.takeIf { it.isNotBlank() }
            ?: "https://verify.signown.app")
        val googleWebClientId = (project.findProperty("SIGNOWN_GOOGLE_WEB_CLIENT_ID")?.toString()?.takeIf { it.isNotBlank() }
            ?: System.getenv("SIGNOWN_GOOGLE_WEB_CLIENT_ID")?.takeIf { it.isNotBlank() }
            ?: "")
        buildConfigField("String", "API_BASE_URL", "\"$apiBaseUrl\"")
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"$googleWebClientId\"")
    }

    val keystorePath = System.getenv("SIGNOWN_KEYSTORE_PATH")
    val keystorePassword = System.getenv("SIGNOWN_KEYSTORE_PASSWORD")
    val keyAliasName = System.getenv("SIGNOWN_KEY_ALIAS")
    val keyPasswordValue = System.getenv("SIGNOWN_KEY_PASSWORD")
    val hasReleaseSigning = !keystorePath.isNullOrBlank() &&
        file(keystorePath).exists() &&
        !keystorePassword.isNullOrBlank() &&
        !keyAliasName.isNullOrBlank() &&
        !keyPasswordValue.isNullOrBlank()

    if (hasReleaseSigning) {
        signingConfigs {
            create("release") {
                storeFile = file(keystorePath!!)
                storePassword = keystorePassword
                keyAlias = keyAliasName
                keyPassword = keyPasswordValue
            }
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(project(":core-crypto"))
    implementation(project(":core-cv"))
    implementation(project(":core-pdf"))

    val composeBom = platform("androidx.compose:compose-bom:2025.01.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.fragment:fragment-ktx:1.8.5")

    // Strong biometric prompt + Google Credential Manager
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.credentials:credentials:1.5.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.5.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")

    // Networking & coroutines
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}

// Bundle all editor resources at build time, including the offline PDF worker.
val editor = rootProject.file("../mobile")
val buildEditor by tasks.registering(Exec::class) {
    workingDir(editor)
    inputs.files(fileTree(editor) { exclude("node_modules/**", "dist/**", "test/**") })
    inputs.file(rootProject.file("../../package-lock.json"))
    inputs.property("apiOrigin",System.getenv("SIGNOWN_API_BASE_URL") ?: "")
    outputs.dir(editor.resolve("dist"))
    commandLine(if (System.getProperty("os.name").startsWith("Windows")) "npm.cmd" else "npm", "run", "build")
}
tasks.named("preBuild").configure { dependsOn(buildEditor) }

import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.util.zip.ZipFile

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val amApkUrl = "https://github.com/Comett1225/AbsentMotion/releases/download/v5.7.0/AbsentMotion-5.7.0-compatible.apk"
val amApkSha256 = "4ca9348aed18565d810f081e1db68e5b02fd70a781c40df0ae4a113f0969cae4"
val amApkCache = rootProject.file(".gradle/amengine-cache/AbsentMotion-5.7.0-compatible.apk")
val generatedJniDir = layout.buildDirectory.dir("generated/jniLibs")

fun sha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(65536)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

val prepareAmEngine = tasks.register("prepareAmEngine") {
    val outputSo = generatedJniDir.map { it.file("arm64-v8a/libamengine.so") }
    outputs.file(outputSo)
    doLast {
        val targetFile = outputSo.get().asFile
        if (targetFile.exists() && targetFile.length() > 0L) {
            return@doLast
        }
        amApkCache.parentFile?.mkdirs()
        if (!amApkCache.exists() || !sha256Hex(amApkCache).equals(amApkSha256, ignoreCase = true)) {
            if (amApkCache.exists()) amApkCache.delete()
            val conn = URI(amApkUrl).toURL().openConnection()
            conn.connectTimeout = 30000
            conn.readTimeout = 180000
            conn.getInputStream().use { input ->
                amApkCache.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            val actual = sha256Hex(amApkCache)
            if (!actual.equals(amApkSha256, ignoreCase = true)) {
                amApkCache.delete()
                error("SHA-256 mismatch for AbsentMotion APK: $actual")
            }
        }
        targetFile.parentFile?.mkdirs()
        ZipFile(amApkCache).use { zip ->
            val entry = zip.getEntry("lib/arm64-v8a/libamengine.so")
                ?: error("lib/arm64-v8a/libamengine.so not found in AbsentMotion APK")
            zip.getInputStream(entry).use { input ->
                targetFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
        }
    }
}

android {
    namespace = "com.amstudio.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.amstudio.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 3
        versionName = "3.0"
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
        debug {
            isMinifyEnabled = false
        }
    }

    sourceSets {
        getByName("main") {
            jniLibs.srcDir(generatedJniDir)
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        viewBinding = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

tasks.named("preBuild") {
    dependsOn(prepareAmEngine)
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("net.sf.kxml:kxml2:2.3.0")
    testImplementation("org.json:json:20240303")
}

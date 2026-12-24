import java.io.File
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "eu.kanade.tachiyomi.extension.ar.nijitranslations"
    compileSdk = 35

    defaultConfig {
        applicationId = "eu.kanade.tachiyomi.extension.ar.nijitranslations"
        minSdk = 26
        targetSdk = 35
        versionCode = 106001
        versionName = "1.6.1"
    }

    signingConfigs {
        if (keystoreProps.isNotEmpty()) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (keystoreProps.isNotEmpty()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    sourceSets {
        getByName("main") {
            java.setSrcDirs(listOf("src"))
            res.setSrcDirs(listOf("res"))
            manifest.srcFile("AndroidManifest.xml")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

dependencies {
    compileOnly("com.github.keiyoushi:extensions-lib:42255ee5fa")
    compileOnly("com.squareup.okhttp3:okhttp:5.4.0")
    compileOnly("org.jsoup:jsoup:1.22.2")
    compileOnly("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    compileOnly("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
}

// The PNG icon is binary and cannot be pushed through the text-only
// connector, so generate it during the build instead. Pure-Kotlin PNG
// writer: java.awt is not available in the Gradle Kotlin DSL script
// classpath, so AWT-based generation fails to compile in CI.
tasks.register("generateLauncherIcon") {
    doLast {
        val out = file("res/mipmap-xxxhdpi/ic_launcher.png")
        if (!out.exists()) {
            out.parentFile.mkdirs()
            val size = 192
            val rgb = 0xdb2777
            val raw = java.io.ByteArrayOutputStream()
            for (y in 0 until size) {
                raw.write(0)
                for (x in 0 until size) {
                    val inner = x in 56..135 && y in 56..135
                    val px = if (inner) 0xffffff else rgb
                    raw.write((px shr 16) and 0xff)
                    raw.write((px shr 8) and 0xff)
                    raw.write(px and 0xff)
                    raw.write(0xff)
                }
            }
            val deflater = java.util.zip.Deflater()
            deflater.setInput(raw.toByteArray())
            deflater.finish()
            val comp = ByteArray(raw.size() + 1024)
            val compLen = deflater.deflate(comp)
            deflater.end()
            fun chunk(type: String, data: ByteArray): ByteArray {
                val baos = java.io.ByteArrayOutputStream()
                val dos = java.io.DataOutputStream(baos)
                dos.writeInt(data.size)
                dos.writeBytes(type)
                dos.write(data)
                val crc = java.util.zip.CRC32()
                crc.update(type.toByteArray(Charsets.US_ASCII))
                crc.update(data)
                dos.writeInt(crc.value.toInt())
                dos.flush()
                return baos.toByteArray()
            }
            val ihdr = java.nio.ByteBuffer.allocate(13)
                .putInt(size).putInt(size)
                .put(8).put(6).put(0).put(0).put(0)
                .array()
            val png = java.io.ByteArrayOutputStream()
            png.write(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a))
            png.write(chunk("IHDR", ihdr))
            png.write(chunk("IDAT", comp.copyOf(compLen)))
            png.write(chunk("IEND", ByteArray(0)))
            out.writeBytes(png.toByteArray())
        }
    }
}
tasks.matching { it.name.startsWith("process") && it.name.endsWith("Resources") }
    .configureEach { dependsOn("generateLauncherIcon") }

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
// connector, so generate it during the build instead.
tasks.register("generateLauncherIcon") {
    doLast {
        val out = file("res/mipmap-xxxhdpi/ic_launcher.png")
        if (!out.exists()) {
            out.parentFile.mkdirs()
            val img = java.awt.image.BufferedImage(192, 192, java.awt.image.BufferedImage.TYPE_INT_ARGB)
            val g = img.createGraphics()
            g.color = java.awt.Color.decode("#db2777")
            g.fillRect(0, 0, 192, 192)
            g.color = java.awt.Color.WHITE
            g.font = java.awt.Font("SansSerif", java.awt.Font.BOLD, 110)
            val fm = g.fontMetrics
            g.drawString("N", (192 - fm.stringWidth("N")) / 2, (192 - fm.height) / 2 + fm.ascent)
            g.dispose()
            javax.imageio.ImageIO.write(img, "png", out)
        }
    }
}
tasks.matching { it.name.startsWith("process") && it.name.endsWith("Resources") }
    .configureEach { dependsOn("generateLauncherIcon") }

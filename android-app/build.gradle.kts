import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application") version "8.13.2"
    id("org.jetbrains.kotlin.android") version "2.2.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.21"
}

android {
    namespace = "com.example.winavf"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.example.winavf"
        minSdk = 36
        targetSdk = 36
        versionCode = 200
        versionName = "1.3.0-compose-ui"
        // The Android 16 AppOps attribution tag for AAudio must stay empty; the
        // placeholder keeps the manifest merger from dropping the attribute.
        manifestPlaceholders["openavfAttributionTag"] = "__OPENAVF_EMPTY_ATTRIBUTION__"
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    externalNativeBuild {
        cmake {
            path = file("native/gpu-probe/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildTypes {
        create("qa") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".releaseqa"
            versionNameSuffix = "-compose"
        }
        create("remote") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".remote"
            versionNameSuffix = "-remote"
        }
    }

    buildFeatures {
        compose = true
        buildConfig = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets.getByName("main") {
        manifest.srcFile("AndroidManifest.compose.xml")
        java.setSrcDirs(listOf("src", "src-kotlin", "generated-src"))
        res.setSrcDirs(listOf("res"))
        assets.setSrcDirs(listOf("compose-assets"))
    }
    // A local QA backend can supply the Windows runtime matching an existing test disk.
    providers.gradleProperty("qaWindowsRuntime").orNull?.let { runtime ->
        val classes = zipTree(file(runtime)).matching { include("**/*.class") }
        classes.visit {
            if (!isDirectory && '$' !in name) {
                sourceSets.getByName("main").java.exclude(path.removeSuffix(".class") + ".java")
            }
        }
        dependencies.add("qaImplementation", files(runtime))
    }
    sourceSets.getByName("test") {
        java.setSrcDirs(listOf("src-test"))
    }

    packaging {
        // Payload native libraries come from the full base APK and are copied
        // with their original compression; install them with the legacy
        // extraction path so the merged APK remains installable.
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "META-INF/versions/**")
        }
    }
}

// The manifest merger rejects an empty <attribution android:tag="">, but
// Android 16 AppOps needs exactly that empty tag for AAudio clients in this
// UID. Keep a sentinel through the merger, then restore the empty value in
// the merged manifest that aapt2 packages.
val attributionSentinel = "__OPENAVF_EMPTY_ATTRIBUTION__"
tasks.configureEach {
    if (name.matches(Regex("process\\w*Manifest"))) {
        doLast {
            outputs.files.files.forEach { f ->
                if (f.isFile && f.name == "AndroidManifest.xml") {
                    val text = f.readText()
                    if (text.contains(attributionSentinel)) {
                        f.writeText(text.replace(attributionSentinel, ""))
                    }
                }
            }
        }
    }
}

// The Compose build ships only the small UI assets; VM payloads come from the
// base APK when the release candidate is assembled.
val syncComposeAssets = tasks.register<Sync>("syncComposeAssets") {
    from("assets/product-ui") { into("product-ui") }
    from("assets/legal-notices") { into("legal-notices") }
    into("compose-assets")
}
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("Assets") }.configureEach {
    dependsOn(syncComposeAssets)
}

// The existing javac pipeline compiles with the JDK's own boot classes plus
// android.jar on the classpath (plain `-source/-target 17`). AGP instead
// passes `--system <android.jar jdkImage>`, which hides a few java.nio.file
// helpers and java.nio covariant returns the inherited Java sources rely on.
// Drop that provider at execution time to match the established compile.
tasks.withType<JavaCompile>().configureEach {
    options.bootstrapClasspath = null
    doFirst {
        options.compilerArgumentProviders.removeAll { it.javaClass.name.endsWith("JdkImageInput") }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        freeCompilerArgs.addAll("-Xjvm-default=all")
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.12.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-text")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material3:material3")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:6.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}


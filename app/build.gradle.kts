import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.security.KeyStore
import java.security.MessageDigest
import java.util.HexFormat
import java.util.Locale
import java.util.Properties
import kotlin.time.Duration.Companion.milliseconds

plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.kspPlugin)
}

val gitHash: String = providers.exec {
    commandLine("git", "rev-parse", "HEAD")
    isIgnoreExitValue = true
}.standardOutput.asText.map { it.trim().uppercase(Locale.getDefault()).substring(0,8) }.getOrElse("UNKNOWN")

val signingPropertiesPath = providers.environmentVariable("WAENHANCER_SIGNING_PROPERTIES").orNull
val configHome = providers.environmentVariable("XDG_CONFIG_HOME").orNull
    ?.takeIf { it.isNotBlank() } ?: "${System.getProperty("user.home")}/.config"
val signingPropertiesFile = rootProject.file(signingPropertiesPath ?: "$configHome/waenhancer/signing.properties")
val signingProperties = Properties().apply {
    if (signingPropertiesFile.isFile) signingPropertiesFile.inputStream().use { load(it) }
}
fun signingProperty(name: String): String? =
    providers.gradleProperty(name).orNull?.takeIf { it.isNotBlank() }
        ?: signingProperties.getProperty(name)?.takeIf { it.isNotBlank() }

val persistentStoreFile = signingProperty("androidStoreFile")?.let { rootProject.file(it) }
val persistentStorePassword = signingProperty("androidStorePassword")
val persistentKeyAlias = signingProperty("androidKeyAlias")
val persistentKeyPassword = signingProperty("androidKeyPassword")
// This is public certificate metadata, not key material. Don't change it for routine updates.
val expectedSignerSha256 = "de0de897d6c739175237c1a66c3d2f540a56db993da251f9771e5789c91f38bc"

val verifyPersistentSigningKey = tasks.register("verifyPersistentSigningKey") {
    group = "verification"
    description = "Check that Android packages use the persistent JSJ WaEnhancer signing key."
    doLast {
        val store = persistentStoreFile
        val storePassword = persistentStorePassword
        val alias = persistentKeyAlias
        if (store == null || !store.isFile || storePassword == null || alias == null || persistentKeyPassword == null) {
            throw GradleException("WaEnhancer signing is not configured. See docs/SIGNING.md; no debug-key fallback is allowed.")
        }
        val certificate = try {
            val keyStore = KeyStore.getInstance(store, storePassword.toCharArray())
            if (keyStore.isKeyEntry(alias)) keyStore.getCertificate(alias) else null
        } catch (error: Exception) {
            throw GradleException("Could not open the WaEnhancer signing key. Verify the keystore and its credentials.", error)
        } ?: throw GradleException("The configured WaEnhancer signing alias has no private-key entry.")
        val actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(certificate.encoded))
        if (actual != expectedSignerSha256) {
            throw GradleException("Wrong WaEnhancer signing certificate: $actual. Expected $expectedSignerSha256. Refusing to build an incompatible update.")
        }
    }
}

android {
    namespace = "com.wmods.wppenhacer"
    //noinspection GradleDependency
    compileSdk = 37
    ndkVersion = "28.2.13676358"

    flavorDimensions += "version"

    productFlavors {
        create("whatsapp") {
            dimension = "version"
            applicationIdSuffix = ""
            isDefault = true
        }
        create("business") {
            dimension = "version"
            applicationIdSuffix = ".w4b"
            resValue("string", "app_name", "Wa Enhancer Business")
        }
    }

    defaultConfig {
        applicationId = "com.wmods.wppenhacer"
        minSdk = 28
        //noinspection OldTargetApi
        targetSdk = 34
        versionCode = 170
        versionName = "1.7.0 ($gitHash)"
        multiDexEnabled = true

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        signingConfigs.create("config") {
            storeFile = persistentStoreFile
            storePassword = persistentStorePassword
            keyAlias = persistentKeyAlias
            keyPassword = persistentKeyPassword
        }

        ndk {
            abiFilters.add("armeabi-v7a")
            abiFilters.add("arm64-v8a")
            abiFilters.add("x86_64")
        }

        buildConfigField("Boolean", "RESET_ON_INSTALL", "true")

    }

    packaging {
        resources {
            excludes += "META-INF/*.kotlin_module"
            excludes += "META-INF/AL2.0"
            excludes += "META-INF/LGPL2.1"
            excludes += "META-INF/LICENSE*"
            excludes += "META-INF/NOTICE*"
            excludes += "okhttp3/**"
            excludes += "kotlin/**"
            excludes += "org/**"
            excludes += "**.properties"
            excludes += "**.bin"
        }

        jniLibs {
            useLegacyPackaging = false
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildTypes {

        debug {
            isMinifyEnabled = project.hasProperty("minify") && project.findProperty("minify").toString().toBoolean()
            //noinspection NotShrinkingResources
            isShrinkResources = false
            signingConfig = signingConfigs["config"]
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }

        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs["config"]
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        viewBinding = true
        buildConfig = true
        aidl = true
        resValues = true
    }


    lint {
        disable += "SelectedPhotoAccess"
        baseline = file("lint-baseline.xml")
    }

    androidResources.additionalParameters += listOf("--allow-reserved-package-id", "--package-id", "0x64")
    // Ship only the languages the app is translated to; libraries bring ~90 others
    androidResources.localeFilters += listOf(
        "en", "ar", "de", "es", "fr", "id", "in", "it", "iw", "pt", "ru", "tr", "zh"
    )

}

androidComponents {
    onVariants { variant ->
        val appName = when (variant.flavorName) {
            "business" -> "WaEnhancer-Business"
            else -> "WaEnhancer"
        }
        variant.outputs.forEach { output ->
            output.outputFileName.set(output.versionName.map { "$appName-$it.apk" })
        }

        val cap = variant.name.replaceFirstChar { c ->
            if (c.isLowerCase()) c.titlecase(Locale.getDefault()) else c.toString()
        }
        val signingTasks = setOf("package${cap}", "assemble${cap}", "bundle${cap}", "sign${cap}Bundle")
        tasks.matching { it.name in signingTasks }.configureEach {
            dependsOn(verifyPersistentSigningKey)
        }

        // Hotfix: YukiHookAPI's KSP generates META-INF/xposed/*, so the java resource
        // merge task must run after it or the entrypoint is missing.
        val kspTask = "ksp${cap}Kotlin"
        tasks.matching { it.name == "merge${cap}JavaResource" }.configureEach {
            dependsOn(kspTask)
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    implementation(libs.colorpicker)
    implementation(libs.dexkit)
    implementation(libs.flatbuffers)
    compileOnly(libs.libxposed.api)
    implementation(platform(libs.yukihook.bom))
    implementation(libs.yukihook.core)
    implementation(libs.yukihook.runtime.libxposed)
    implementation(libs.yukihook.extension.kavaref)
    implementation(libs.kavaref.core)
    implementation(libs.kavaref.extension)
    ksp(libs.yukihook.compiler)
    ksp(libs.androidx.room.compiler)

    implementation(libs.core)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.documentfile)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.fragment)
    implementation(libs.androidx.navigation.fragment)
    implementation(libs.androidx.navigation.ui)
    implementation(libs.androidx.preference)
    implementation(libs.androidx.room.runtime)
    implementation(libs.rikkax.appcompat)
    implementation(libs.rikkax.core)
    implementation(libs.material)
    implementation(libs.rikkax.material)
    implementation(libs.rikkax.material.preference)
    implementation(libs.rikkax.widget.borderview)
    implementation(libs.jstyleparser)
    implementation(libs.okhttp)
    implementation(libs.filepicker)
    implementation(libs.betterypermissionhelper)
    implementation(libs.bcpkix.jdk18on)
    implementation(libs.arscblamer)
    implementation(libs.markwon.core)
}


configurations.all {
    exclude("androidx.appcompat", "appcompat")
    exclude("org.jetbrains.kotlin", "kotlin-stdlib-jdk7")
    exclude("org.jetbrains.kotlin", "kotlin-stdlib-jdk8")
}

tasks.configureEach {
    if (name.endsWith("ReleaseArtProfile")) {
        enabled = false
    }
}

interface InjectedExecOps {
    @get:Inject val execOps: ExecOperations
}


afterEvaluate {
    listOf("installWhatsappDebug", "installBusinessDebug").forEach { taskName ->
        tasks.findByName(taskName)?.doLast {
            runCatching {
                val injected = project.objects.newInstance<InjectedExecOps>()
                runBlocking {
                    delay(1000.milliseconds)
                    injected.execOps.exec {
                        commandLine(
                            "adb",
                            "shell",
                            "am",
                            "force-stop",
                            project.properties["debug_package_name"]?.toString()
                        )
                    }
                    delay(3000.milliseconds)
                    injected.execOps.exec {
                        commandLine(
                            "adb",
                            "shell",
                            "am",
                            "start",
                            "-n",
                            "$(cmd package resolve-activity --brief ${project.properties["debug_package_name"]} | tail -n 1)"
                        )
                    }
                }
            }
        }
    }
}

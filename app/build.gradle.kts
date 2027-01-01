import com.android.build.api.variant.impl.VariantOutputImpl
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// ---- Release signing ----------------------------------------------------------------------
// Release APKs are signed with release keys whose location and passwords come from properties
// files OUTSIDE the repository (storeFile, relative to the file's folder or absolute;
// storePassword; keyAlias; keyPassword):
//   -Ptalq.signing=<file>, else ~/.talq-android/signing.properties
// Without its file a release APK is left UNSIGNED (for F-Droid or whoever rebuilds it
// to sign or to compare). Debug builds use the debug key. Android only updates an app from an APK signed with the
// same key.
val talqHome = File(System.getProperty("user.home"), ".talq-android")
fun propertyFile(name: String): File? = (findProperty(name) as String?)?.trim()?.takeIf { it.isNotEmpty() }?.let { file(it) }

/** The signing settings in [f], or null when there is no such file. */
fun signingProps(f: File?): Properties? {
    if (f == null || !f.isFile) return null
    val p = Properties().apply { f.reader(Charsets.UTF_8).use { load(it) } }
    val missing = listOf("storeFile", "storePassword", "keyAlias", "keyPassword").filter { p.getProperty(it).isNullOrBlank() }
    if (missing.isNotEmpty()) throw GradleException("$f lacks ${missing.joinToString()}.")
    return p
}
val signingFile: File = propertyFile("talq.signing") ?: talqHome.resolve("signing.properties")
val releaseKey: Properties? = signingProps(signingFile)

android {
    namespace = "talq.app"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "io.github.kalinbogatzevski.talq"
        minSdk = 26
        targetSdk = 36
        versionCode = 117
        versionName = "0.31.1"
        // The build with the car's screen says so in its name ("0.29.5-car"): it goes out beside a build without it.
        if (providers.gradleProperty("talq.car").orNull == "true") versionNameSuffix = "-car"
        // The release's codename, shown on "About this release" and on the list's chip; it changes with each release
        // line, together with res/drawable-nodpi/whats_new_picture.jpg (the story is in ui/about/AboutReleaseScreen.kt).
        buildConfigField("String", "CODENAME", "\"Surva\"")
        // Calls bring libwebrtc's native library (12 MB for arm64, 7 MB for 32-bit ARM, more
        // for x86). Phones and tablets are ARM; x86 builds would only serve emulators and a few
        // Chromebooks, at three times the size.
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    // Native libraries compressed in the APK: a much smaller download, unpacked once on install.
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    signingConfigs {
        releaseKey?.let { props ->
            create("releaseKey") {
                storeFile = signingFile.parentFile.resolve(props.getProperty("storeFile").trim())
                storePassword = props.getProperty("storePassword")
                keyAlias = props.getProperty("keyAlias").trim()
                keyPassword = props.getProperty("keyPassword")
            }
        }
    }

    // The generic brand uses either push route: google includes the embedded FCM distributor
    // (no Firebase SDK or Google account); foss needs a UnifiedPush distributor app.
    // F-Droid builds genericFoss; GitHub and Google Play use genericGoogle.
    flavorDimensions += listOf("brand", "push")
    productFlavors {
        create("generic") {
            dimension = "brand"
            // Debug builds retain the debug key; without a release key the release APK is unsigned.
            signingConfig = if (releaseKey != null) signingConfigs.getByName("releaseKey") else null
        }
        create("google") {
            dimension = "push"
            buildConfigField("boolean", "GOOGLE_PUSH", "true")
        }
        create("foss") {
            dimension = "push"
            buildConfigField("boolean", "GOOGLE_PUSH", "false")
        }
    }
    buildTypes {
        // -Ptalq.beside=true: a build with its own id and name ("TalQ test"), installed beside the real app, which
        // it never touches: for trying things out on a phone that is in use. The release build too (shrunk as the real
        // one, but signed with the debug key, so it updates the debug one): for a last look before a release.
        debug {
            if (providers.gradleProperty("talq.beside").orNull == "true") applicationIdSuffix = ".rtest"
        }
        // The build to hand out: shrunk (R8 drops unused code and resources, which takes the
        // APK from about 32 MB to under 4 MB) and not debuggable, so it also runs faster.
        // Signed with the release key when there is one; otherwise left unsigned.
        // Android only updates an installed app from an APK
        // signed with the same key, so a self-built APK cannot update one built elsewhere:
        // uninstall that first (which signs you out).
        // mapping.txt (app/build/outputs/mapping/<variant>/) decodes its stack traces: keep it
        // with every APK you hand out.
        release {
            // No git revision stamped into the APK: the same source then builds the same bytes
            // from any checkout (a clone at a tag, a worktree, F-Droid's build server).
            vcsInfo.include = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (providers.gradleProperty("talq.beside").orNull == "true") {
                applicationIdSuffix = ".rtest"
                signingConfig = signingConfigs.getByName("debug")
            }
        }
    }
    if (providers.gradleProperty("talq.beside").orNull == "true") {
        for (type in listOf("debug", "release")) sourceSets.getByName(type).res.directories.add("src/beside/res")
        sourceSets.getByName("debug").manifest.srcFile("src/beside/AndroidManifest.xml")
    }
    // -Ptalq.car=true: with TalQ's screen for Android Auto (src/car), so the car shows its calls. For Google Play's
    // internal and closed tests only: Google refuses such an app in open testing and production.
    if (providers.gradleProperty("talq.car").orNull == "true") {
        val release = sourceSets.getByName("release")
        release.manifest.srcFile("src/car/AndroidManifest.xml")
        release.res.directories.add("src/car/res")
        release.kotlin.directories.add("src/car/kotlin")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    // The dependency list AGP would put into the APK is encrypted for Google Play only, and
    // F-Droid's scanner rejects such a blob. App bundles (Play) keep it.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = true
    }
}

androidComponents {
    // APK names: TalQ-android-<version>.apk (google), TalQ-android-<version>-foss.apk
    // (foss). Each variant has its own output
    // folder, so debug and release share the name.
    onVariants { variant ->
        val flavors = variant.productFlavors.map { it.second }
        val suffix = if ("foss" in flavors) "-foss" else ""
        variant.outputs.forEach { output ->
            val named = output as? VariantOutputImpl
                ?: throw GradleException("The APK naming in app/build.gradle.kts needs updating for this Android Gradle Plugin.")
            named.outputFileName.set(output.versionName.map { "TalQ-android-$it$suffix.apk" })
        }
        // "What's new" after an update: this version's CHANGELOG.md section, as assets/whats_new.md.
        val whatsNew = tasks.register<WhatsNewTask>("whatsNew${variant.name.replaceFirstChar { it.uppercase() }}") {
            changelog.set(rootProject.layout.projectDirectory.file("CHANGELOG.md"))
            version.set(android.defaultConfig.versionName ?: "")
            car.set(providers.gradleProperty("talq.car").orNull == "true")
        }
        variant.sources.assets?.addGeneratedSourceDirectory(whatsNew, WhatsNewTask::outputDir)
    }
}

/** Writes the CHANGELOG.md section of [version] ("## <version>" up to the next "## ") to whats_new.md. */
abstract class WhatsNewTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val changelog: RegularFileProperty

    @get:Input
    abstract val version: Property<String>

    /** Built with the car's screen: only then the points that begin with "Test version only" are told. */
    @get:Input
    abstract val car: Property<Boolean>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun write() {
        val lines = changelog.get().asFile.readLines()
        val start = lines.indexOfFirst { it.trim() == "## ${version.get()}" }
        var told = true
        val text = if (start < 0) "" else lines.drop(start + 1).takeWhile { !it.startsWith("## ") }.filter { line ->
            if (line.startsWith("- ")) told = car.get() || !line.startsWith("- Test version only")
            told
        }.joinToString("\n").trim()
        val dir = outputDir.get().asFile
        dir.mkdirs()
        dir.resolve("whats_new.md").writeText(text)
    }
}

dependencies {
    implementation(project(":shared"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.process)
    implementation(libs.navigation.compose)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.ktor)
    implementation(libs.ktor.client.okhttp)
    implementation(libs.datastore.preferences)
    implementation(libs.androidx.browser)
    implementation(libs.unifiedpush.connector)
    // Calls: libwebrtc (media) and core-telecom (system call integration).
    implementation(libs.webrtc.android)
    implementation(libs.core.telecom)
    implementation(libs.androidx.window)
    // Call backgrounds: the person segmentation model runs on LiteRT's CPU interpreter (both push variants).
    implementation(libs.litert)
    // Push through Google Play services without an extra app: google variants only.
    "googleImplementation"(libs.unifiedpush.embedded.fcm)
    implementation(libs.work.runtime.ktx)
    implementation(libs.exifinterface)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.media3.ui)
    // Videos made smaller before they are sent.
    implementation(libs.media3.transformer)
    implementation(libs.media3.effect)
    debugImplementation(libs.compose.ui.tooling)
    if (providers.gradleProperty("talq.car").orNull == "true") {
        releaseImplementation(libs.car.app)
        releaseImplementation(libs.car.app.projected)
    }
}

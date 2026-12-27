import com.android.build.api.artifact.SingleArtifact
import java.io.BufferedReader
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import org.gradle.api.artifacts.component.ModuleComponentIdentifier

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val releaseSigningVariables = listOf(
    "LUNA_KEYSTORE_FILE", "LUNA_KEYSTORE_PASSWORD", "LUNA_KEY_ALIAS", "LUNA_KEY_PASSWORD",
)
val releaseSigningValues = releaseSigningVariables.associateWith { providers.environmentVariable(it).orNull }
val hasReleaseSigning = releaseSigningValues.values.any { it != null }
require(!hasReleaseSigning || releaseSigningValues.values.all { !it.isNullOrEmpty() }) {
    "Set all four signing variables (${releaseSigningVariables.joinToString()})."
}
val signReleaseWithDebugKey = providers.gradleProperty("signReleaseWithDebugKey").orNull?.let {
    requireNotNull(it.toBooleanStrictOrNull()) { "signReleaseWithDebugKey must be true or false." }
} ?: false
require(!hasReleaseSigning || !signReleaseWithDebugKey) {
    "Release credentials and debug signing cannot be combined."
}

android {
    namespace = "com.lunacalendar.app"
    compileSdk = 37
    buildToolsVersion = "36.0.0"
    defaultConfig {
        applicationId = "com.lunacalendar.app"
        minSdk = 26
        targetSdk = 37
        versionCode = 28
        versionName = "1.0.2"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildFeatures { compose = true }
    // Keep the region index offsets seekable. Each region is compressed independently.
    androidResources { noCompress += "hdb" }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    if (hasReleaseSigning) {
        signingConfigs.create("release") {
            storeFile = rootProject.file(requireNotNull(releaseSigningValues["LUNA_KEYSTORE_FILE"]))
            storePassword = releaseSigningValues["LUNA_KEYSTORE_PASSWORD"]
            keyAlias = releaseSigningValues["LUNA_KEY_ALIAS"]
            keyPassword = releaseSigningValues["LUNA_KEY_PASSWORD"]
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = when {
                hasReleaseSigning -> signingConfigs.getByName("release")
                signReleaseWithDebugKey -> signingConfigs.getByName("debug")
                else -> null
            }
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    lint { abortOnError = true }
    testOptions { unitTests.isIncludeAndroidResources = true }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation(project(":core"))
    implementation(platform("androidx.compose:compose-bom:2026.08.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.fragment:fragment:1.8.9")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.startup:startup-runtime:1.1.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel:2.9.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test:core:1.7.0")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
}
tasks.withType<Test>().configureEach {
    providers.environmentVariable("LUNA_ROBOLECTRIC_DIR").orNull?.let { root ->
        val sdks = rootProject.file("$root/sdk")
        systemProperty("robolectric.dependency.dir", sdks.absolutePath)
        systemProperty("robolectric.offline", "true")
        inputs.files(sdks).withPropertyName("robolectricSdks").withPathSensitivity(PathSensitivity.RELATIVE)
    }
    jvmArgs("--enable-native-access=ALL-UNNAMED", "--add-opens=java.base/java.lang=ALL-UNNAMED", "--add-opens=java.base/java.io=ALL-UNNAMED")
}

androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
    val apkDir = variant.artifacts.get(SingleArtifact.APK)
    val loader = variant.artifacts.getBuiltArtifactsLoader()
    val suffix = if (System.getProperty("os.name").startsWith("Windows")) ".exe" else ""
    val buildTools = android.buildToolsVersion
    val tools = androidComponents.sdkComponents.sdkDirectory.map { it.dir("build-tools/$buildTools") }
    val license = rootProject.layout.projectDirectory.file("LICENSE").asFile
    val assets = layout.projectDirectory.dir("src/main/assets").asFile
    val notices = files(
        assets.resolve("luna-license.txt"),
        assets.resolve("third-party-notices.txt"),
        fileTree(assets.resolve("licenses")),
    )
    val runtimeModules = configurations.named("releaseRuntimeClasspath").map { configuration ->
        configuration.incoming.resolutionResult.allComponents.mapNotNull { component ->
            (component.id as? ModuleComponentIdentifier)?.displayName
        }.toSortedSet()
    }
    val verify = tasks.register("checkReleaseApk") {
        group = "verification"
        description = "Checks permissions, assets and Android entry points in the optimized APK."
        inputs.dir(apkDir)
        inputs.property("runtimeModules", runtimeModules)
        inputs.files(license, notices).withPathSensitivity(PathSensitivity.RELATIVE)
        doLast {
            val shipped = assets.resolve("third-party-notices.txt").readLines()
                .filter { it.matches(Regex("""[\w.-]+:[\w.-]+:[^\s:]+""")) }.toSet()
            val resolved = runtimeModules.get()
            check(resolved == shipped) {
                "Review third-party-notices.txt. Missing: ${resolved - shipped}. Obsolete: ${shipped - resolved}."
            }
            val apk = loader.load(apkDir.get())?.elements?.singleOrNull()?.outputFile
                ?: error("Expected a single APK")
            ZipFile(apk).use { zip ->
                check(zip.getEntry("assets/holidays/dates.hdb")?.method == ZipEntry.STORED)
                check(zip.getEntry("assets/holidays/index.tsv") != null)
                check(assets.resolve("luna-license.txt").readText().endsWith(license.readText())) {
                    "The packaged GPL text differs from LICENSE."
                }
                for (source in notices) {
                    val name = "assets/${source.relativeTo(assets).invariantSeparatorsPath}"
                    val entry = checkNotNull(zip.getEntry(name)) { "Missing $name" }
                    check(zip.getInputStream(entry).use { it.readBytes() }.contentEquals(source.readBytes())) {
                        "Packaged $name differs from source."
                    }
                }
            }
            fun runSdk(tool: String, vararg args: String, read: (BufferedReader) -> Unit) {
                val exe = tools.get().file(tool + suffix).asFile.absolutePath
                val process = ProcessBuilder(exe, *args, apk).redirectError(ProcessBuilder.Redirect.INHERIT).start()
                process.inputStream.bufferedReader(Charsets.ISO_8859_1).use(read)
                check(process.waitFor() == 0) { "$tool failed" }
            }
            runSdk("aapt2", "dump", "permissions") { lines ->
                val permissions = lines.readText()
                check("android.permission.INTERNET" !in permissions)
                check("android.permission.READ_CALENDAR" in permissions && "android.permission.WRITE_CALENDAR" in permissions)
            }
            val missing = mutableSetOf(
                "Lcom/lunacalendar/app/LunaApplication;()V",
                "Lcom/lunacalendar/app/widget/MonthWidget;()V",
                "Lcom/lunacalendar/app/widget/AgendaWidget;()V",
                "Lcom/lunacalendar/app/widget/AgendaRowsService;()V",
                "Lcom/lunacalendar/app/widget/WidgetSetupActivity;()V",
                "Lcom/lunacalendar/app/widget/WidgetRevealActivity;()V",
                "Lcom/lunacalendar/app/widget/WidgetReceiver;()V",
                "Lcom/lunacalendar/app/MainActivity;()V",
                "Lcom/lunacalendar/app/ui/CalendarViewModel;(Landroid/app/Application;)V",
                "Lcom/lunacalendar/app/data/ExportJob;()V",
                "Lcom/lunacalendar/app/data/ExportReceiver;()V",
                "Lcom/lunacalendar/app/data/CalendarChangeJob;()V",
                "Lcom/lunacalendar/app/data/CalendarAlarmReceiver;()V",
                "Lcom/lunacalendar/app/data/EncryptedReminderReceiver;()V",
                "Lcom/lunacalendar/app/data/SharedReminderReceiver;()V",
            )
            runSdk("dexdump", "-n") { lines ->
                var owner = ""
                while (true) {
                    val line = lines.readLine() ?: break
                    if (line.startsWith("  Class descriptor")) owner = line.substringAfter("'").substringBefore("'")
                    else if (line.endsWith("'<init>'")) {
                        val signature = lines.readLine().substringAfter("'").substringBefore("'")
                        if ("PUBLIC" in lines.readLine()) missing.remove(owner + signature)
                    }
                }
            }
            check(missing.isEmpty()) { "Missing public constructors: $missing" }
        }
    }
    tasks.configureEach { if (name == "assembleRelease") dependsOn(verify) }
}

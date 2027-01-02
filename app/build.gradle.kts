import com.android.build.api.dsl.ApplicationExtension
import java.util.Properties
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.plugins.BasePluginExtension

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

// Package the same texts that accompany the source tree. The blur-compose AAR
// contributes its own Apache license and renderer notice via the asset merger.
abstract class CollectLicenseAssets : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val texts: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val destination: DirectoryProperty

    @get:Inject
    abstract val files: FileSystemOperations

    @TaskAction
    fun collect() {
        files.sync {
            from(texts)
            into(destination)
            eachFile { path = "licenses/miniwindow/$name" }
            duplicatesStrategy = DuplicatesStrategy.FAIL
        }
    }
}

val licenseAssets = tasks.register<CollectLicenseAssets>("collectLicenseAssets") {
    texts.from(rootProject.file("LICENSE"), rootProject.file("NOTICE"),
        rootProject.fileTree("licenses") { include("*.txt") })
    destination.set(layout.buildDirectory.dir("generated/miniwindow/assets"))
}

androidComponents.onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(licenseAssets, CollectLicenseAssets::destination)
}

// A release must ship an inventory matching the actual resolved external artifacts.
// Excluding project components also avoids resolving alternate AGP project outputs.
abstract class CheckRuntimeNotices : DefaultTask() {
    @get:Input
    abstract val modules: ListProperty<String>

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val notice: RegularFileProperty

    @TaskAction
    fun checkInventory() {
        val coordinates = Regex("""[a-zA-Z0-9_.-]+:[a-zA-Z0-9_.-]+:[a-zA-Z0-9_.+-]+""")
        val listed = notice.get().asFile.readLines().filter(coordinates::matches)
        val runtime = modules.get()
        check(runtime.isNotEmpty() && listed == runtime) {
            "Review licenses/android-dependencies.txt. Missing: ${runtime - listed.toSet()}. " +
                "Obsolete: ${listed - runtime.toSet()}. Keep unique coordinates sorted."
        }
    }
}

val verifyRuntimeNotices = tasks.register<CheckRuntimeNotices>("verifyRuntimeNotices") {
    group = "verification"
    notice.set(rootProject.layout.projectDirectory.file("licenses/android-dependencies.txt"))
}

androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { release ->
    val modules = release.runtimeConfiguration.incoming.artifactView {
        componentFilter { it is ModuleComponentIdentifier }
    }.artifacts.resolvedArtifacts.map { resolved ->
        resolved.map { it.id.componentIdentifier.displayName }.distinct().sorted()
    }
    verifyRuntimeNotices.configure { this.modules.set(modules) }
}

tasks.matching { it.name == "check" || it.name == "preReleaseBuild" }.configureEach {
    dependsOn(verifyRuntimeNotices)
}

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.isFile) {
        file.inputStream().use { load(it) }
    }
}

fun signingProp(propKey: String, envKey: String): String? =
    localProps.getProperty(propKey)?.takeIf { it.isNotBlank() }
        ?: System.getenv(envKey)?.takeIf { it.isNotBlank() }

val releaseStorePath = signingProp("signing.storeFile", "KEYSTORE_FILE")
val releaseStorePassword = signingProp("signing.storePassword", "KEYSTORE_PASSWORD")
val releaseKeyAlias = signingProp("signing.keyAlias", "KEY_ALIAS")
val releaseKeyPassword = signingProp("signing.keyPassword", "KEY_PASSWORD")
val hasReleaseSigning = releaseStorePath != null &&
    file(releaseStorePath).isFile &&
    releaseStorePassword != null &&
    releaseKeyAlias != null &&
    releaseKeyPassword != null

// miniWindowBuild increments for every app APK. miniWindowKernelBuild only increments
// when system-injected code (host, window-core, or IPC) changes.
val miniWindowVersion = "1.2.1"
val miniWindowBuild = 107
val miniWindowKernelBuild = 95

extensions.configure<BasePluginExtension> {
    archivesName.set("MiniWindow")
}

extensions.configure<ApplicationExtension> {
    namespace = "com.jiushuin.miniwindow"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.jiushuin.miniwindow"
        minSdk = 33
        targetSdk = 36
        versionCode = miniWindowBuild
        versionName = miniWindowVersion
        buildConfigField("int", "KERNEL_VERSION_CODE", miniWindowKernelBuild.toString())

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseStorePath!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            if (providers.gradleProperty("isolatedTest").orNull == "true") {
                applicationIdSuffix = ".verification"
            }
        }
        release {
            isShrinkResources = true
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = if (hasReleaseSigning) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        aidl = true
        buildConfig = true
        compose = true
    }
}

dependencies {
    implementation(project(":window-core"))
    implementation(project(":blur-compose"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)

    // Sidebar and app picker
    implementation(libs.androidx.recyclerview)

    implementation(libs.androidx.room.runtime)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.room.ktx)

    compileOnly(libs.xposed.api)

    compileOnly(project(":platform-contracts"))

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}

// Gradle excludes .gitignore and .gitattributes by default. Stage just those three
// known files under ordinary names without changing global file exclusions.
val sourceMetadata = tasks.register("prepareSourceMetadata") {
    val root = rootProject.layout.projectDirectory
    val files = listOf(".gitattributes", ".gitignore", "app/.gitignore")
        .associateWith { root.file(it).asFile }
    val target = layout.buildDirectory.dir("source-metadata")
    inputs.files(files.values).withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.dir(target)
    doLast {
        for ((name, file) in files) {
            val output = target.get().file(name.replace(".git", "git")).asFile
            output.parentFile.mkdirs()
            file.copyTo(output, overwrite = true)
        }
    }
}

// A corresponding source distribution must build without local state or any signing key.
tasks.register<Zip>("sourceZip") {
    group = "build"
    description = "Package MiniWindow sources, tests, notices and the Gradle wrapper."
    dependsOn(verifyRuntimeNotices)
    archiveFileName.set("MiniWindow-$miniWindowVersion-$miniWindowBuild-source.zip")
    destinationDirectory.set(rootProject.layout.buildDirectory.dir("distributions"))
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    includeEmptyDirs = false
    duplicatesStrategy = DuplicatesStrategy.FAIL
    from(sourceMetadata) {
        include("gitignore", "gitattributes", "app/gitignore")
        rename { ".$it" }
    }
    from(rootProject.layout.projectDirectory) {
        isCaseSensitive = false
        include("README.md", "README_EN.md", "LICENSE", "NOTICE", "docx/**", "licenses/*.txt")
        include("gradle.properties", "gradle/libs.versions.toml", "gradle/wrapper/gradle-wrapper.*",
            "build.gradle.kts", "settings.gradle.kts", "gradlew", "gradlew.bat", "local.properties.example")
        for (module in listOf("window-core", "app", "platform-contracts", "blur-compose")) {
            include("$module/build.gradle.kts", "$module/src/**")
        }
        include("app/proguard-rules.pro")

        // Zip reads the working tree directly, including files ignored by Git.
        exclude("blur-compose/examples/**", "blur-compose/README.md", "blur-compose/DESIGN.md", "docx/media/README.md")
        exclude("**/build/**", "**/.gradle/**", "**/.kotlin/**", "**/.idea/**", "**/.vscode/**",
            "**/.codex/**", "**/.cursor/**", "**/.trae/**", "**/.windsurf/**", "**/openspec/**",
            "**/_work/**", "**/private/**", "**/captures/**", "**/.externalNativeBuild/**", "**/.cxx/**")
        exclude("**/local.properties", "**/keystore.properties", "**/signing.properties",
            "**/key.properties", "**/secrets.properties", "**/google-services.json", "**/.env*",
            "**/*.keystore", "**/*.jks", "**/*.pem", "**/*.p12", "**/*.pfx", "**/*.p8",
            "**/*.der", "**/*.key")
        exclude("**/*.apk", "**/*.aab", "**/*.aar", "**/*.apks", "**/*.idsig", "**/output-metadata.json",
            "**/*.bak", "**/*.tmp", "**/*.log", "**/*.hprof", "**/*.iml", "**/.DS_Store", "**/Thumbs.db",
            "**/misc.xml", "**/deploymentTargetDropDown.xml", "**/render.experimental.xml",
            "**/AGENTS.md", "**/*claude*", "**/*claude*/**")
        filesMatching("gradlew") { permissions { unix("rwxr-xr-x") } }
    }
}

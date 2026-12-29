import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileSystemOperations
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.LocalState
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.library)
}

val domainMinSdk = 26
val phoneAbi = providers.gradleProperty("jm.phoneAbi").get()

android {
    namespace = "com.par9uet.jm.domain"
    compileSdk = 36
    defaultConfig {
        minSdk = domainMinSdk
        ndk { abiFilters += phoneAbi }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
    }
    ndkVersion = "28.2.13676358"
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
}

androidComponents {
    val selectedNdk = sdkComponents.ndkDirectory
    val offlineBuild = gradle.startParameter.isOffline
    val compileNativeCore = tasks.register<CompileNativeCore>("compileNativeCore") {
        crateDirectory.set(layout.projectDirectory.dir("src/main/rust"))
        cargoTargetDirectory.set(layout.buildDirectory.dir("nativeCore/cargo"))
        jniLibsDirectory.set(layout.buildDirectory.dir("generated/nativeCore/jniLibs"))
        ndkDirectory.set(selectedNdk)
        minApi = domainMinSdk
        abi = phoneAbi
        offline = offlineBuild
    }
    onVariants { variant ->
        checkNotNull(variant.sources.jniLibs).addGeneratedSourceDirectory(
            compileNativeCore, CompileNativeCore::jniLibsDirectory
        )
    }
}

@DisableCachingByDefault(because = "Uses the locally installed Rust and Android NDK toolchains")
abstract class CompileNativeCore @Inject constructor(
    private val execOperations: ExecOperations,
    private val fileSystemOperations: FileSystemOperations,
) : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val crateDirectory: DirectoryProperty

    @get:Internal
    abstract val ndkDirectory: DirectoryProperty

    @get:LocalState
    abstract val cargoTargetDirectory: DirectoryProperty

    @get:OutputDirectory
    abstract val jniLibsDirectory: DirectoryProperty

    @get:Input
    var minApi: Int = 0

    @get:Input
    lateinit var abi: String

    @get:Internal
    var offline: Boolean = false

    init {
        // Cargo checks its own toolchain and reuses outputs in cargoTargetDirectory.
        outputs.upToDateWhen { false }
    }

    @TaskAction
    fun compile() {
        val output = jniLibsDirectory.get().asFile
        fileSystemOperations.delete { delete(output) }
        execOperations.exec {
            workingDir(crateDirectory.get().asFile)
            environment("ANDROID_NDK_HOME", ndkDirectory.get().asFile.absolutePath)
            environment("CARGO_TARGET_DIR", cargoTargetDirectory.get().asFile.absolutePath)
            commandLine(buildList {
                addAll(listOf("cargo", "ndk", "--platform", minApi.toString(), "-o", output.absolutePath))
                addAll(listOf("-t", abi))
                addAll(listOf("build", "--release", "--locked"))
                if (offline) add("--offline")
            })
        }
        val library = output.resolve("$abi/libjm_core.so")
        check(library.isFile && library.length() > 0) { "Missing Rust core for $abi: $library" }
    }
}

kotlin {
    compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17 }
}

dependencies {
    coreLibraryDesugaring(libs.desugar.jdk.libs)
    api(project(":core:model"))
    api(project(":core:common"))
    api(project(":data:repository"))
    api(project(":data:storage"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.gson)
    implementation(libs.okio)
    api(libs.androidx.work.runtime.ktx)
    // The scheduler still uses Room internally. Keep its previous runtime
    // version without adding Room, KSP or a second writer to the download DB.
    constraints {
        api(libs.androidx.room.runtime)
    }
    api(libs.coil.compose)
    api(libs.paging3.runtime)
    implementation(libs.koin.androidx.compose)
    implementation(libs.koin.androidx.workmanager)

    // 仅取 Compose 的状态与图形原语（mutableStateOf / ImageBitmap），
    // 不引入 material / navigation 等 UI 组件——服务层不该反向依赖界面。
    implementation(platform(libs.androidx.compose.bom))
    api(libs.androidx.ui.graphics)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation("io.mockk:mockk:1.13.17")
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.junit)
}

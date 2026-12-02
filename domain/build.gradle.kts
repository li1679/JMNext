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

val nativeStripsEnabled = providers.gradleProperty("jmNativeStrips")
    .map { it.toBooleanStrict() }.getOrElse(false)
val domainMinSdk = 26

android {
    namespace = "com.par9uet.jm.domain"
    compileSdk = 36
    defaultConfig {
        minSdk = domainMinSdk
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
    }
    if (nativeStripsEnabled) ndkVersion = "28.2.13676358"
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
}

if (nativeStripsEnabled) {
    androidComponents {
        val selectedNdk = sdkComponents.ndkDirectory
        val compileNativeStrips = tasks.register<CompileNativeStrips>("compileNativeStrips") {
            crateDirectory.set(layout.projectDirectory.dir("src/main/rust"))
            cargoTargetDirectory.set(layout.buildDirectory.dir("nativeStrips/cargo"))
            jniLibsDirectory.set(layout.buildDirectory.dir("generated/nativeStrips/jniLibs"))
            ndkDirectory.set(selectedNdk)
            minApi = domainMinSdk
        }
        onVariants { variant ->
            checkNotNull(variant.sources.jniLibs).addGeneratedSourceDirectory(
                compileNativeStrips, CompileNativeStrips::jniLibsDirectory
            )
        }
    }
}

@DisableCachingByDefault(because = "Uses the locally installed Rust and Android NDK toolchains")
abstract class CompileNativeStrips @Inject constructor(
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

    init {
        // Cargo checks its own toolchain and reuses outputs in cargoTargetDirectory.
        outputs.upToDateWhen { false }
    }

    @TaskAction
    fun compile() {
        val abis = listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
        val output = jniLibsDirectory.get().asFile
        fileSystemOperations.delete { delete(output) }
        execOperations.exec {
            workingDir(crateDirectory.get().asFile)
            environment("ANDROID_NDK_HOME", ndkDirectory.get().asFile.absolutePath)
            environment("CARGO_TARGET_DIR", cargoTargetDirectory.get().asFile.absolutePath)
            commandLine(buildList {
                addAll(listOf("cargo", "ndk", "--platform", minApi.toString(), "-o", output.absolutePath))
                for (abi in abis) addAll(listOf("-t", abi))
                addAll(listOf("build", "--release", "--locked", "--offline"))
            })
        }
        for (abi in abis) {
            val library = output.resolve("$abi/libjm_native_strips.so")
            check(library.isFile && library.length() > 0) { "Missing native strips library for $abi: $library" }
        }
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
    implementation(project(":data:network"))
    implementation(project(":data:database"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.gson)
    implementation(libs.okhttp)
    api(libs.androidx.work.runtime.ktx)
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

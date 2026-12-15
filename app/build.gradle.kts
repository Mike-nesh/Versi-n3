import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.security.KeyFactory
import java.security.interfaces.RSAPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.Properties as JavaProperties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt.android)
    alias(libs.plugins.detekt)
}

val crashlyticsEnabled = providers.gradleProperty("ENABLE_CRASHLYTICS").orNull == "true"
if (crashlyticsEnabled) {
    require(file("google-services.json").isFile) {
        "ENABLE_CRASHLYTICS requires app/google-services.json."
    }
    pluginManager.apply("com.google.gms.google-services")
    pluginManager.apply("com.google.firebase.crashlytics")
}

val releaseProperties = JavaProperties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun releaseSetting(name: String): String = providers.gradleProperty(name).orNull
    ?: releaseProperties.getProperty(name, "")
fun buildConfigString(value: String): String = "\"" + value
    .replace("\\", "\\\\").replace("\"", "\\\"")
    .replace("\n", "\\n").replace("\r", "\\r") + "\""

val releaseSha = releaseSetting("EXPECTED_RELEASE_SHA256")
val releaseAdAppId = releaseSetting("ADMOB_APPLICATION_ID")
val releaseAdUnitId = releaseSetting("ADMOB_REWARDED_AD_UNIT_ID")
val rewardsApi = releaseSetting("REWARDS_API_BASE_URL")
val rewardsPublicKey = releaseSetting("REWARDS_RECEIPT_PUBLIC_KEY")
val integrityProject = releaseSetting("PLAY_INTEGRITY_CLOUD_PROJECT_NUMBER")
val releaseKeystoreFile = releaseSetting("RELEASE_KEYSTORE_FILE")
val releaseKeystorePassword = releaseSetting("RELEASE_KEYSTORE_PASSWORD")
val releaseKeyAlias = releaseSetting("RELEASE_KEY_ALIAS")
val releaseKeyPassword = releaseSetting("RELEASE_KEY_PASSWORD")
val releaseSigningConfigured = listOf(
    releaseKeystoreFile,
    releaseKeystorePassword,
    releaseKeyAlias,
    releaseKeyPassword,
).all(String::isNotBlank)

android {
    namespace = "com.thapp.gamebooster"

    compileSdk = 37
    compileSdkMinor = 1
    ndkVersion = "28.2.13676358"

    signingConfigs {
        if (releaseSigningConfigured) {
            create("production") {
                storeFile = file(releaseKeystoreFile)
                storePassword = releaseKeystorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    defaultConfig {
        applicationId = "com.thapp.gamebooster"
        minSdk = 24
        targetSdk = 37
        versionCode = 5
        versionName = "1.2.1"
        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
        }

        buildConfigField("String", "EXPECTED_RELEASE_SHA256", buildConfigString(releaseSha))
        buildConfigField("String", "REWARDS_API_BASE_URL", buildConfigString(rewardsApi))
        buildConfigField("String", "REWARDS_RECEIPT_PUBLIC_KEY", buildConfigString(rewardsPublicKey))
        buildConfigField("String", "PLAY_INTEGRITY_CLOUD_PROJECT_NUMBER", buildConfigString(integrityProject))
        buildConfigField("String", "ADMOB_REWARDED_AD_UNIT_ID", buildConfigString(releaseAdUnitId))
        manifestPlaceholders["admobApplicationId"] = releaseAdAppId
    }

    buildTypes {
        release {
            if (releaseSigningConfigured) {
                signingConfig = signingConfigs.getByName("production")
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "src/main/keepRules/rules.keep",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }

    lint {
        abortOnError = true
        warningsAsErrors = true
        disable += setOf("GradleDependency", "NewerVersionAvailable")
    }

    buildFeatures {
        aidl = true
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            merges += "META-INF/services/kotlinx.coroutines.CoroutineExceptionHandler"
            merges += "META-INF/services/kotlinx.coroutines.internal.MainDispatcherFactory"
        }
    }
}

dependencies {
    coreLibraryDesugaring(libs.desugar.jdk.libs)
    implementation(project(":core"))
    implementation(project(":privileged"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.profileinstaller)
    implementation(libs.androidx.material3.window.sizes)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)

    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.navigation.compose)

    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.security.crypto)

    implementation(libs.play.services.ads)
    implementation(libs.user.messaging.platform)
    implementation(libs.google.play.integrity)

    if (crashlyticsEnabled) {
        implementation(platform("com.google.firebase:firebase-bom:34.4.0"))
        implementation("com.google.firebase:firebase-crashlytics")
        implementation("com.google.firebase:firebase-crashlytics-ndk")
    }
}

abstract class GenerateGbDaemonAssets @Inject constructor(
    private val commands: ExecOperations,
) : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val nativeSource: DirectoryProperty
    @get:Input abstract val sdkPath: Property<String>
    @get:Input abstract val nativeBuildType: Property<String>
    @get:Input abstract val minAndroidApi: Property<Int>
    @get:Input abstract val pinnedNdkVersion: Property<String>
    @get:Input abstract val pinnedCmakeVersion: Property<String>
    @get:Internal abstract val cmakeWorkDirectory: DirectoryProperty
    @get:OutputDirectory abstract val assetsDirectory: DirectoryProperty
    @get:OutputDirectory abstract val jniLibsDirectory: DirectoryProperty

    @TaskAction
    fun crossCompileAndPackage() {
        val sdk = File(sdkPath.get())
        val cmakeDir = File(sdk, "cmake/${pinnedCmakeVersion.get()}/bin")
        val executableExtension =
            if (System.getProperty("os.name").startsWith("Windows", true)) ".exe" else ""
        val cmake = File(cmakeDir, "cmake$executableExtension")
        val ninja = File(cmakeDir, "ninja$executableExtension")
        val toolchain = File(
            sdk, "ndk/${pinnedNdkVersion.get()}/build/cmake/android.toolchain.cmake")
        require(cmake.isFile && ninja.isFile && toolchain.isFile) {
            "Missing pinned CMake/NDK components (CMake " +
                "${pinnedCmakeVersion.get()}, NDK ${pinnedNdkVersion.get()})."
        }
        val output = assetsDirectory.get().asFile
        if (output.exists()) require(output.deleteRecursively()) {
            "Cannot reset generated daemon asset directory."
        }
        require(output.mkdirs()) { "Cannot create generated daemon assets." }
        val jniOutput = jniLibsDirectory.get().asFile
        if (jniOutput.exists()) require(jniOutput.deleteRecursively()) {
            "Cannot reset generated daemon jniLibs directory."
        }
        require(jniOutput.mkdirs()) { "Cannot create generated daemon jniLibs." }
        val isReleaseBuild = nativeBuildType.get().equals("Release", ignoreCase = true)
        val rustProfileDir = if (isReleaseBuild) "release" else "debug"
        val manifest = StringBuilder("format=GBD1\nminSdk=${minAndroidApi.get()}\n")
        for (abi in listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")) {
            val rustTriple = when (abi) {
                "arm64-v8a" -> "aarch64-linux-android"
                "armeabi-v7a" -> "armv7-linux-androideabi"
                "x86_64" -> "x86_64-linux-android"
                "x86" -> "i686-linux-android"
                else -> error("Unsupported Rust ABI: $abi")
            }
            val rustProject = File(nativeSource.get().asFile, "vpn_core")
            val rustTargetDir = File(cmakeWorkDirectory.get().asFile, "cargo/$abi")
            val cxxIncludeDir = File(rustTargetDir, "gb_cxx_include")
            require(rustProject.resolve("Cargo.toml").isFile) {
                "Rust vpn_core Cargo.toml is missing."
            }
            require(rustTargetDir.isDirectory || rustTargetDir.mkdirs()) {
                "Cannot create Cargo target directory for $abi."
            }
            val cargoArgs = mutableListOf(
                "cargo", "ndk", "-t", abi, "--platform", minAndroidApi.get().toString(),
                "build",
            )
            if (isReleaseBuild) {
                cargoArgs += "--release"
            }
            cargoArgs += listOf(
                "--manifest-path",
                rustProject.resolve("Cargo.toml").absolutePath,
            )
            commands.exec {
                workingDir(rustProject)
                environment("CARGO_TARGET_DIR", rustTargetDir.absolutePath)
                environment("ANDROID_NDK_HOME", File(sdk, "ndk/${pinnedNdkVersion.get()}").absolutePath)
                environment("GB_VPN_CXX_EXPORT_DIR", cxxIncludeDir.absolutePath)
                commandLine(cargoArgs)
            }
            val rustArchive = File(
                rustTargetDir, "$rustTriple/$rustProfileDir/libvpn_core.a")
            require(rustArchive.isFile && rustArchive.length() > 0L) {
                "cargo-ndk did not emit $rustProfileDir libvpn_core.a for $abi."
            }
            require(
                File(cxxIncludeDir, "rust/cxx.h").isFile &&
                    File(cxxIncludeDir, "vpn_core/src/ipc/cxx_bridge.rs.h").isFile,
            ) {
                "vpn_core build.rs did not export cxxbridge headers for $abi."
            }

            val buildFolder = File(cmakeWorkDirectory.get().asFile, abi)
            require(buildFolder.isDirectory || buildFolder.mkdirs()) {
                "Cannot create CMake directory for $abi."
            }
            commands.exec {
                commandLine(
                    cmake.absolutePath,
                    "-S", nativeSource.get().asFile.absolutePath,
                    "-B", buildFolder.absolutePath, "-G", "Ninja",
                    "-DCMAKE_TOOLCHAIN_FILE=${toolchain.absolutePath}",
                    "-DCMAKE_MAKE_PROGRAM=${ninja.absolutePath}",
                    "-DANDROID_ABI=$abi",
                    "-DANDROID_PLATFORM=android-${minAndroidApi.get()}",
                    "-DANDROID_STL=c++_static",
                    "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON",
                    "-DCMAKE_BUILD_TYPE=${nativeBuildType.get()}",
                    "-DCMAKE_POSITION_INDEPENDENT_CODE=ON",
                    "-DVPN_CORE_ARCHIVE=${rustArchive.absolutePath}",
                    "-DVPN_CORE_CXX_INCLUDE_DIR=${cxxIncludeDir.absolutePath}",
                    "-DGB_VPN_USE_CORROSION=OFF",
                )
            }
            commands.exec {
                commandLine(cmake.absolutePath, "--build", buildFolder.absolutePath,
                    "--target", "gb_masterd", "gb_vpn_core", "--parallel", "2")
            }
            val vpnCoreShared = File(buildFolder, "libgb_vpn_core.so")
            require(vpnCoreShared.isFile && vpnCoreShared.length() in 1..(32L * 1024 * 1024)) {
                "CMake did not emit the JNI shared library for $abi."
            }
            val vpnCoreJni = File(jniOutput, "$abi/libgb_vpn_core.so")
            require(vpnCoreJni.parentFile.isDirectory || vpnCoreJni.parentFile.mkdirs())
            vpnCoreShared.copyTo(vpnCoreJni, overwrite = true)
            val vpnHeader = ByteArray(20)
            vpnCoreShared.inputStream().use { input ->
                require(input.read(vpnHeader) == vpnHeader.size) {
                    "Truncated vpn_core JNI ELF header for $abi."
                }
            }
            val vpnMachine = (vpnHeader[18].toInt() and 0xff) or
                ((vpnHeader[19].toInt() and 0xff) shl 8)
            require(vpnHeader[0] == 0x7f.toByte() &&
                vpnHeader[1] == 'E'.code.toByte() &&
                vpnHeader[2] == 'L'.code.toByte() &&
                vpnHeader[3] == 'F'.code.toByte() &&
                vpnHeader[4] == (if (abi == "arm64-v8a" || abi == "x86_64") 2 else 1).toByte() &&
                vpnHeader[5] == 1.toByte() &&
                vpnHeader[16] == 3.toByte() &&
                vpnMachine == when (abi) {
                    "arm64-v8a" -> 183
                    "armeabi-v7a" -> 40
                    "x86_64" -> 62
                    "x86" -> 3
                    else -> -1
                }) {
                "Unexpected JNI ELF architecture for $abi."
            }
            val executable = File(buildFolder, "gb_masterd")
            require(executable.isFile && executable.length() in 1..(32L * 1024 * 1024)) {
                "NDK did not emit a bounded Android executable for $abi."
            }
            val header = ByteArray(20)
            executable.inputStream().use { input ->
                require(input.read(header) == header.size) {
                    "Truncated ELF header for $abi."
                }
            }
            val elfType = (header[16].toInt() and 0xff) or
                ((header[17].toInt() and 0xff) shl 8)
            val elfClass = if (abi == "arm64-v8a" || abi == "x86_64") 2 else 1
            val elfMachine = when (abi) {
                "arm64-v8a" -> 183
                "armeabi-v7a" -> 40
                "x86_64" -> 62
                "x86" -> 3
                else -> error("Unsupported ABI: $abi")
            }
            val machine = (header[18].toInt() and 0xff) or
                ((header[19].toInt() and 0xff) shl 8)
            require(header[0] == 0x7f.toByte() &&
                header[1] == 'E'.code.toByte() &&
                header[2] == 'L'.code.toByte() &&
                header[3] == 'F'.code.toByte() &&
                header[4] == elfClass.toByte() &&
                header[5] == 1.toByte() && elfType == 3 &&
                machine == elfMachine) {
                "Unexpected ELF class or architecture for $abi."
            }
            val asset = File(output, "gamebooster-daemon-v2/$abi/gb_masterd")
            require(asset.parentFile.isDirectory || asset.parentFile.mkdirs())
            executable.copyTo(asset, overwrite = true)
            val sharedObj = File(jniOutput, "$abi/libgb_masterd.so")
            require(sharedObj.parentFile.isDirectory || sharedObj.parentFile.mkdirs())
            executable.copyTo(sharedObj, overwrite = true)
            val digest = MessageDigest.getInstance("SHA-256")
            asset.inputStream().use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val size = input.read(buffer)
                    if (size < 0) break
                    digest.update(buffer, 0, size)
                }
            }
            val sha = digest.digest().joinToString("") {
                "%02x".format(it.toInt() and 0xff)
            }
            manifest.append("sha256.$abi=$sha\nsize.$abi=${asset.length()}\n")
        }
        File(output, "gamebooster-daemon-v2/manifest.properties")
            .writeText(manifest.toString(), Charsets.US_ASCII)
    }
}

val gameboosterSdkPath = providers.provider {
    val sdkProperty = rootProject.file("local.properties")
    val fromLocal = JavaProperties().apply {
        if (sdkProperty.isFile) sdkProperty.inputStream().use { load(it) }
    }.getProperty("sdk.dir")
    System.getenv("ANDROID_HOME")?.takeIf(String::isNotBlank)
        ?: System.getenv("ANDROID_SDK_ROOT")?.takeIf(String::isNotBlank)
        ?: fromLocal?.takeIf(String::isNotBlank)
        ?: error("Android SDK not found. Configure sdk.dir in local.properties.")
}

androidComponents {
    onVariants(selector().all()) { variant ->
        val variantName = variant.name
        val taskName = "generate${variantName.replaceFirstChar { it.uppercaseChar() }}GbDaemonAssets"
        val generator = tasks.register<GenerateGbDaemonAssets>(taskName) {
            nativeSource.set(rootProject.layout.projectDirectory.dir("native"))
            sdkPath.set(gameboosterSdkPath)
            pinnedNdkVersion.set("28.2.13676358")
            pinnedCmakeVersion.set("3.22.1")
            minAndroidApi.set(24)
            nativeBuildType.set(
                if (variant.buildType == "release") "Release" else "Debug")
            cmakeWorkDirectory.set(
                layout.buildDirectory.dir("generated/nativeDaemonCMake/$variantName"))
            assetsDirectory.set(
                layout.buildDirectory.dir("generated/assets/gbDaemon/$variantName"))
            jniLibsDirectory.set(
                layout.buildDirectory.dir("generated/jniLibs/gbDaemon/$variantName"))
        }
        variant.sources.assets?.addGeneratedSourceDirectory(
            generator, GenerateGbDaemonAssets::assetsDirectory)
        variant.sources.jniLibs?.addGeneratedSourceDirectory(
            generator, GenerateGbDaemonAssets::jniLibsDirectory)
    }
}

tasks.withType<KotlinJvmCompile>().configureEach {
    compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
}

val validateReleaseConfiguration by tasks.registering {
    doLast {
        val backendUri = runCatching { URI(rewardsApi) }.getOrNull()
        require(
            backendUri?.scheme == "https" && !backendUri.host.isNullOrBlank() &&
                    backendUri.userInfo == null && backendUri.query == null && backendUri.fragment == null &&
                    backendUri.path in listOf("", "/") && !rewardsApi.contains("CONFIGURAR"),
        ) {
            "Configure REWARDS_API_BASE_URL with your deployed HTTPS Worker origin."
        }
        require(releaseSigningConfigured) {
            "Configure the four RELEASE_KEYSTORE and RELEASE_KEY values."
        }
        require(file(releaseKeystoreFile).isFile) {
            "RELEASE_KEYSTORE_FILE must point to an existing production keystore."
        }
        require(integrityProject.toLongOrNull()?.let { it > 0L } == true) {
            "Configure PLAY_INTEGRITY_CLOUD_PROJECT_NUMBER."
        }
        require(
            runCatching {
                val bytes = Base64.getDecoder().decode(rewardsPublicKey)
                val key = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(bytes))
                (key as RSAPublicKey).modulus.bitLength() >= 2048
            }.getOrDefault(false),
        ) { "Configure REWARDS_RECEIPT_PUBLIC_KEY with the generated public key." }
        require(Regex("[A-Fa-f0-9]{64}").matches(releaseSha.replace(":", ""))) {
            "Configure EXPECTED_RELEASE_SHA256 with the production signing certificate."
        }
        require(
            Regex("ca-app-pub-[0-9]{16}~[0-9]{10}").matches(releaseAdAppId) &&
                    !releaseAdAppId.startsWith("ca-app-pub-3940256099942544"),
        ) {
            "Configure ADMOB_APPLICATION_ID with a production AdMob application ID."
        }
        require(
            Regex("ca-app-pub-[0-9]{16}/[0-9]{10}").matches(releaseAdUnitId) &&
                    !releaseAdUnitId.startsWith("ca-app-pub-3940256099942544"),
        ) {
            "Configure ADMOB_REWARDED_AD_UNIT_ID with a production rewarded ad unit."
        }
    }
}

val validateReleaseBoundaries by tasks.registering {
    doLast {
        val manifest = file("src/main/AndroidManifest.xml")
            .readText(Charsets.UTF_8)
        val appScript = file("build.gradle.kts").readText(Charsets.UTF_8)
        val privilegedScript = project(":privileged")
            .file("build.gradle.kts").readText(Charsets.UTF_8)
        val catalog = rootProject.file("gradle/libs.versions.toml")
            .readText(Charsets.UTF_8)
        val propertiesText = rootProject.file("gradle.properties")
            .readText(Charsets.UTF_8)
        require(!manifest.contains("rikka.shizuku.ShizukuProvider") &&
            !manifest.contains("moe.shizuku.privileged.api")) {
            "Release must not expose a Shizuku provider or package query."
        }
        require(!manifest.contains("AdbShellHandoffProvider")) {
            "Release manifest must not declare the legacy AdbShellHandoffProvider."
        }

        val bannedDependency = "implementation(" + "libs.shizuku."
        require(!appScript.contains(bannedDependency) &&
            !privilegedScript.contains(bannedDependency) &&
            !catalog.contains("dev.rikka.shizuku")) {
            "Shizuku SDK dependency is not permitted in the production APK."
        }
        require(!privilegedScript.contains("conscrypt") &&
            !privilegedScript.contains("okhttp.tls") &&
            !privilegedScript.contains("com.squareup.okio")) {
            "Legacy JVM TLS/Conscrypt dependencies are not permitted in :privileged; ADB TLS runs in Rust."
        }
        val appRules = file("src/main/keepRules/rules.keep")
        val privilegedRules = project(":privileged").file("consumer-rules.pro")
        require(appRules.isFile && privilegedRules.isFile) {
            "Scoped R8 rules for app and privileged AIDL are required."
        }
        val appRulesText = appRules.readText(Charsets.UTF_8)
        require(appRulesText.contains("NativeVpnCore") &&
            appRulesText.contains("NativeVpnHostBridge") &&
            appRulesText.contains("NativeAdbCore") &&
            appRulesText.contains("NativeIpcBridge") &&
            !appRulesText.contains("NativeTunCallbacks") &&
            !appRulesText.contains("HybridTunPacketReader") &&
            !appRulesText.contains("AdbShellServer") &&
            !appRulesText.contains("IAdbPrivilegedService") &&
            !appRulesText.contains("GbmdCodec") &&
            !appRulesText.contains("BinaryProtocolCodec")) {
            "R8 keep rules must protect NativeVpnCore, NativeVpnHostBridge, NativeAdbCore, and NativeIpcBridge without legacy JNI/ADB/IPC entries."
        }
        val privilegedRulesText = privilegedRules.readText(Charsets.UTF_8)
        require(privilegedRulesText.contains("ICommandService") &&
            privilegedRulesText.contains("TypedRootService") &&
            privilegedRulesText.contains("NativeAdbCore") &&
            privilegedRulesText.contains("NativeIpcBridge") &&
            !privilegedRulesText.contains("AdbShellServer") &&
            !privilegedRulesText.contains("IAdbPrivilegedService") &&
            !privilegedRulesText.contains("GbmdCodec") &&
            !privilegedRulesText.contains("BinaryProtocolCodec")) {
            "Privileged consumer rules must protect Root Binder + NativeAdbCore + NativeIpcBridge and exclude legacy ADB/IPC entries."
        }
        val bannedLegacyVpnFiles = listOf(
            file("src/main/java/com/thapp/gamebooster/engines/vpn/PacketRefuser.java"),
            file("src/main/java/com/thapp/gamebooster/infrastructure/system_apis/VpnBlockLoopRunner.kt"),
            file("src/main/java/com/thapp/gamebooster/engines/vpn/relay/HybridTunPacketReader.kt"),
            file("src/main/java/com/thapp/gamebooster/engines/vpn/relay/HybridVpnTransportCoordinator.kt"),
            file("src/main/java/com/thapp/gamebooster/engines/vpn/relay/HybridVpnServiceAssembler.kt"),
            file("src/main/java/com/thapp/gamebooster/engines/vpn/relay/ProtectedTcpFlowManager.kt"),
            file("src/main/java/com/thapp/gamebooster/engines/vpn/relay/ProtectedTcpRelay.kt"),
            file("src/main/java/com/thapp/gamebooster/engines/vpn/relay/ProtectedTcpQuota.kt"),
            file("src/main/java/com/thapp/gamebooster/engines/vpn/relay/ProtectedUdpRelay.kt"),
            file("src/main/java/com/thapp/gamebooster/engines/vpn/relay/DnsPacketGateway.kt"),
            project(":core").file("src/main/kotlin/com/thapp/gamebooster/core/net/TcpFlowMachine.kt"),
            project(":core").file("src/main/kotlin/com/thapp/gamebooster/core/net/TcpPacketCodec.kt"),
            project(":core").file("src/main/kotlin/com/thapp/gamebooster/core/net/UdpPacketCodec.kt"),
            project(":core").file("src/main/kotlin/com/thapp/gamebooster/core/net/DnsWireCodec.kt"),
            project(":core").file("src/main/kotlin/com/thapp/gamebooster/core/net/DnsResponseCache.kt"),
            project(":core").file("src/main/kotlin/com/thapp/gamebooster/core/net/IcmpTooBigCodec.kt"),
            project(":core").file("src/main/kotlin/com/thapp/gamebooster/core/net/UidBandwidthLimiter.kt"),
            project(":core").file("src/main/kotlin/com/thapp/gamebooster/core/net/VpnIngressPreflight.kt"),
            project(":core").file("src/main/kotlin/com/thapp/gamebooster/core/net/VpnTunSourceGuard.kt"),
            project(":core").file("src/main/kotlin/com/thapp/gamebooster/core/net/NetworkByteOrder.kt"),
            project(":core").file("src/main/kotlin/com/thapp/gamebooster/core/net/PacketDestinationRules.kt"),
            rootProject.file("native/vpn_core/src/tun_loop.rs"),
        )
        val presentLegacyVpn = bannedLegacyVpnFiles.filter { it.exists() }
        require(presentLegacyVpn.isEmpty()) {
            "Legacy JVM/loopback VPN data-plane files must not exist: ${presentLegacyVpn.joinToString()}"
        }
        val bannedLegacyAdbFiles = listOf(
            file("src/main/java/com/thapp/gamebooster/infrastructure/adb_wireless/AdbTunnelCommandTransport.kt"),
            file("src/main/java/com/thapp/gamebooster/infrastructure/adb_wireless/AdbTunnelMutations.kt"),
            file("src/main/java/com/thapp/gamebooster/infrastructure/adb_wireless/handoff"),
            project(":core").file("src/main/kotlin/com/thapp/gamebooster/core/shell/AdbShellHandoffProtocol.kt"),
            project(":privileged").file("src/main/java/com/thapp/gamebooster/infrastructure/adb_wireless/AdbLocalTransport.kt"),
            project(":privileged").file("src/main/java/com/thapp/gamebooster/infrastructure/adb_wireless/AdbKeyStoreVault.kt"),
            project(":privileged").file("src/main/java/com/thapp/gamebooster/infrastructure/adb_wireless/AdbTls13Handshake.kt"),
            project(":privileged").file("src/main/java/com/thapp/gamebooster/privileged/adb/AdbShellBootstrapper.kt"),
            project(":privileged").file("src/main/java/com/thapp/gamebooster/privileged/adb/AdbClientEngine.kt"),
            project(":privileged").file("src/main/java/com/thapp/gamebooster/privileged/adb/AdbWire.kt"),
            project(":privileged").file("src/main/java/com/thapp/gamebooster/privileged/adb/AdbPairingProtocol.kt"),
            project(":privileged").file("src/main/java/com/thapp/gamebooster/privileged/adb/Spake2Ed25519.kt"),
            project(":privileged").file("src/main/java/com/thapp/gamebooster/privileged/adb/AdbPublicKeyCodec.kt"),
            project(":privileged").file("src/main/java/com/thapp/gamebooster/privileged/adb/AdbRsaIdentity.kt"),
            project(":privileged").file("src/main/java/com/thapp/gamebooster/privileged/adb/AdbTlsIdentity.kt"),
            project(":privileged").file("src/main/java/com/thapp/gamebooster/privileged/adb/AdbTlsServerIdentity.kt"),
            project(":privileged").file("src/main/java/com/thapp/gamebooster/privileged/adb/EncryptedAdbTlsCredential.kt"),
            project(":privileged").file("src/main/java/com/thapp/gamebooster/privileged/adb/AdbShellV2.kt"),
            project(":privileged").file("src/main/java/com/thapp/gamebooster/privileged/adb/AdbSyncClient.kt"),
            project(":privileged").file("src/main/aidl/com/thapp/gamebooster/privileged/adb/IAdbPrivilegedService.aidl"),
            project(":privileged").file("src/main/java/com/thapp/gamebooster/privileged/shell"),
        )
        val presentLegacyAdb = bannedLegacyAdbFiles.filter { it.exists() }
        require(presentLegacyAdb.isEmpty()) {
            "Legacy Kotlin/AIDL ADB protocol files must not exist: ${presentLegacyAdb.joinToString()}"
        }
        val bannedLegacyIpcFiles = listOf(
            rootProject.file("native/ipc/PacketFraming.cpp"),
            rootProject.file("native/ipc/PacketFraming.hpp"),
            rootProject.file("native/ipc/VpnMetricsClient.cpp"),
            rootProject.file("native/ipc/VpnMetricsClient.hpp"),
            rootProject.file("native/ipc/AdbDaemonProbe.cpp"),
            rootProject.file("native/ipc/AdbDaemonProbe.hpp"),
            rootProject.file("native/vpn_core/src/ffi.rs"),
            project(":privileged").file("src/main/java/com/thapp/gamebooster/infrastructure/ipc/BinaryProtocolCodec.kt"),
            project(":privileged").file("src/main/java/com/thapp/gamebooster/infrastructure/ipc/GbmdCodec.kt"),
            project(":privileged").file("src/main/java/com/thapp/gamebooster/infrastructure/adb_wireless/DaemonEndpointContract.kt"),
            file("src/main/java/com/thapp/gamebooster/infrastructure/persistence/profile"),
            file("src/main/java/com/thapp/gamebooster/infrastructure/persistence/rollback"),
        )
        val presentLegacyIpc = bannedLegacyIpcFiles.filter { it.exists() }
        require(presentLegacyIpc.isEmpty()) {
            "Legacy C++/Kotlin IPC framing and persistence codec files must not exist: ${presentLegacyIpc.joinToString()}"
        }
        require(!file("src/main/assets/licenses").exists()) {
            "Bundled third-party license assets must not be packaged."
        }
        require(!file("src/main/java/hev").exists() &&
            fileTree("src/main/jniLibs") { include("**/libhev-socks5-tunnel.so") }.files.isEmpty()) {
            "Bundled third-party native VPN binaries must not be packaged."
        }
        require(!propertiesText.contains("android.enableR8.fullMode=false") &&
            !propertiesText.contains("android.r8.optimizedResourceShrinking=false") &&
            !propertiesText.contains("android.r8.strictFullModeForKeepRules=false")) {
            "Do not globally disable or relax R8 for release."
        }
        val activeSources = listOf(
            file("src/main/java"),
            project(":privileged").file("src/main/java"),
        )
        val leaked = activeSources.asSequence()
            .filter { it.isDirectory }
            .flatMap { it.walkTopDown().filter { f ->
                f.isFile && (f.extension == "kt" || f.extension == "java")
            }.asSequence() }
            .filter { f ->
                val source = f.readText(Charsets.UTF_8)
                source.contains("import rikka.shizuku.") ||
                    source.contains("import moe.shizuku.") ||
                    source.contains("import org.conscrypt.") ||
                    source.contains("import okhttp3.tls.")
            }.map { it.path }.toList()
        require(leaked.isEmpty()) {
            "Forbidden Shizuku or legacy JVM TLS imports remain: ${leaked.joinToString()}"
        }
    }
}

val validatePlayPolicyContracts by tasks.registering {
    doLast {
        val manifest = file("src/main/AndroidManifest.xml").readText(Charsets.UTF_8)
        val accessibility = file("src/main/res/xml/gb2_accessibility_service.xml")
            .readText(Charsets.UTF_8)
        val tags = Regex("""(?s)<service\b[^>]*>""").findAll(manifest).map { it.value }.toList()
        val vpn = tags.singleOrNull { it.contains(".infrastructure.system_apis.LoopbackVpnFirewallService") }
        val assist = tags.singleOrNull { it.contains(".assist.GameAssistAccessibilityService") }
        require(vpn != null &&
            vpn.contains("""android:exported="true" """.trim()) &&
            vpn.contains("""android:permission="android.permission.BIND_VPN_SERVICE" """.trim())) {
            "VPN service must retain Android's BIND_VPN_SERVICE boundary."
        }
        require(assist != null &&
            assist.contains("""android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE" """.trim()) &&
            accessibility.contains("""android:canRetrieveWindowContent="false" """.trim()) &&
            accessibility.contains("""android:canPerformGestures="false" """.trim()) &&
            !accessibility.contains("""android:isAccessibilityTool="true" """.trim())) {
            "Accessibility scope or its protected service contract changed: review user disclosure."
        }
        val foregroundCount = tags.count { it.contains("""android:foregroundServiceType="specialUse" """.trim()) }
        val reasonCount = Regex("android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE")
            .findAll(manifest).count()
        require(foregroundCount > 0 && foregroundCount == reasonCount &&
            manifest.contains("android.permission.FOREGROUND_SERVICE_SPECIAL_USE")) {
            "All specialUse foreground services need an explicit in-manifest reason and permission."
        }
        require(listOf("MANAGE_EXTERNAL_STORAGE", "REQUEST_INSTALL_PACKAGES")
            .none { manifest.contains("android.permission.$it") }) {
            "A newly sensitive package/storage permission requires explicit policy review."
        }
        val extraction = file("src/main/res/xml/data_extraction_rules.xml").readText(Charsets.UTF_8)
        require(!extraction.contains("gb_local_vip_v1") &&
            !extraction.contains("adb") && !extraction.contains("receipt")) {
            "Do not include local trust material in cross-device backup."
        }
    }
}
tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    dependsOn(validateReleaseConfiguration, validateReleaseBoundaries, validatePlayPolicyContracts)
}

detekt {
    buildUponDefaultConfig = true
    config.setFrom(files("detekt.yml"))

    baseline = file("detekt-baseline.xml")
}

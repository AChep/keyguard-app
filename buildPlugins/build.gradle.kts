plugins {
    `java-gradle-plugin`
    `kotlin-dsl`
}

group = "com.artemchep.keyguard.buildplugins"

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(libs.versions.jdk.get().toInt()))
}

// Plugins that the main build provides at run time, for the fixtures that apply them.
val fixturePlugins = configurations.create("fixturePlugins") {
    isCanBeConsumed = false
}

dependencies {
    implementation("com.android.tools.build:gradle:${libs.versions.androidPlugin.get()}")
    implementation("org.jetbrains.kotlin:kotlin-gradle-plugin:${libs.versions.kotlin.get()}")
    implementation("io.insert-koin:koin-compiler-gradle-plugin:${libs.versions.koinCompiler.get()}")
    compileOnly("dev.detekt:detekt-gradle-plugin:${libs.versions.detekt.get()}")
    compileOnly("org.jlleitschuh.gradle:ktlint-gradle:${libs.versions.ktlintPlugin.get()}")
    compileOnly("app.cash.licensee:licensee-gradle-plugin:${libs.versions.licenseCheckPlugin.get()}")
    fixturePlugins("org.jlleitschuh.gradle:ktlint-gradle:${libs.versions.ktlintPlugin.get()}")
    testImplementation(gradleTestKit())
    testImplementation("junit:junit:${libs.versions.junit.get()}")
}

tasks.pluginUnderTestMetadata {
    pluginClasspath.from(fixturePlugins)
}

tasks.withType<Test>().configureEach {
    systemProperty("keyguard.test.gradleUserHome", gradle.gradleUserHomeDir.absolutePath)
    systemProperty("keyguard.test.offline", gradle.startParameter.isOffline.toString())
    systemProperty("keyguard.test.koinVersion", libs.versions.koin.get())
    systemProperty("keyguard.test.ktlintVersion", libs.versions.ktlint.get())
    // BuildSlotsScriptTest runs it.
    inputs.file("../gradle/init.d/keyguard-build-slots.init.gradle.kts").withPathSensitivity(PathSensitivity.NONE)
}

gradlePlugin {
    plugins {
        register("koin") {
            id = "keyguard.koin"
            implementationClass = "com.artemchep.keyguard.buildplugins.di.KoinConventionPlugin"
        }
        register("jvmE2e") {
            id = "keyguard.jvm-e2e"
            implementationClass = "com.artemchep.keyguard.buildplugins.testing.JvmE2eConventionPlugin"
        }
        register("kotlinMultiplatform") {
            id = "keyguard.kotlin-multiplatform"
            implementationClass = "com.artemchep.keyguard.buildplugins.kotlin.KotlinMultiplatformConventionPlugin"
        }
        register("kotlinMultiplatformLibrary") {
            id = "keyguard.kotlin-multiplatform-library"
            implementationClass = "com.artemchep.keyguard.buildplugins.kotlin.KotlinMultiplatformLibraryConventionPlugin"
        }
        register("applicationRoot") {
            id = "keyguard.application-root"
            implementationClass =
                "com.artemchep.keyguard.buildplugins.application.ApplicationRootConventionPlugin"
        }
        register("androidApplication") {
            id = "keyguard.android-application"
            implementationClass = "com.artemchep.keyguard.buildplugins.android.AndroidApplicationConventionPlugin"
        }
        register("androidLibrary") {
            id = "keyguard.android-library"
            implementationClass = "com.artemchep.keyguard.buildplugins.android.AndroidLibraryConventionPlugin"
        }
        register("androidTest") {
            id = "keyguard.android-test"
            implementationClass = "com.artemchep.keyguard.buildplugins.android.AndroidTestConventionPlugin"
        }
        register("ktlintConvention") {
            id = "keyguard.ktlint"
            implementationClass = "com.artemchep.keyguard.buildplugins.quality.KtlintConventionPlugin"
        }
        register("qualityConvention") {
            id = "keyguard.quality"
            implementationClass = "com.artemchep.keyguard.buildplugins.quality.QualityConventionPlugin"
        }
        register("cryptoDependencyCheck") {
            id = "keyguard.crypto-dependency-check"
            implementationClass = "com.artemchep.keyguard.buildplugins.nativecrypto.CryptoDependencyCheckPlugin"
        }
        register("resourcesCommon") {
            id = "keyguard.resources-common"
            implementationClass = "com.artemchep.keyguard.buildplugins.resources.ResourcesCommonPlugin"
        }
        register("cargoCommon") {
            id = "keyguard.cargo-common"
            implementationClass = "com.artemchep.keyguard.buildplugins.cargo.CargoCommonPlugin"
        }
        register("rustMultiplatformLibrary") {
            id = "keyguard.rust-multiplatform-library"
            implementationClass =
                "com.artemchep.keyguard.buildplugins.cargo.RustMultiplatformLibraryPlugin"
        }
        register("rustDesktopLibrary") {
            id = "keyguard.rust-desktop-library"
            implementationClass =
                "com.artemchep.keyguard.buildplugins.cargo.RustDesktopLibraryPlugin"
        }
        register("rustJniLibrary") {
            id = "keyguard.rust-jni-library"
            implementationClass =
                "com.artemchep.keyguard.buildplugins.cargo.RustJniLibraryPlugin"
        }
        register("rustAppleLibrary") {
            id = "keyguard.rust-apple-library"
            implementationClass =
                "com.artemchep.keyguard.buildplugins.cargo.RustAppleLibraryPlugin"
        }
        register("rustWasmLibrary") {
            id = "keyguard.rust-wasm-library"
            implementationClass = "com.artemchep.keyguard.buildplugins.cargo.RustWasmLibraryPlugin"
        }
        register("androidSshAgent") {
            id = "keyguard.android-ssh-agent"
            implementationClass = "com.artemchep.keyguard.buildplugins.androidagent.AndroidSshAgentPlugin"
        }
        register("androidGpgAgent") {
            id = "keyguard.android-gpg-agent"
            implementationClass = "com.artemchep.keyguard.buildplugins.androidagent.AndroidGpgAgentPlugin"
        }
        register("nativeCryptoConsumer") {
            id = "keyguard.native-crypto-consumer"
            implementationClass = "com.artemchep.keyguard.buildplugins.cargo.NativeCryptoConsumerPlugin"
        }
        register("nativeIoConsumer") {
            id = "keyguard.native-io-consumer"
            implementationClass = "com.artemchep.keyguard.buildplugins.cargo.NativeIoConsumerPlugin"
        }
        register("nativeAgeConsumer") {
            id = "keyguard.native-age-consumer"
            implementationClass = "com.artemchep.keyguard.buildplugins.cargo.NativeAgeConsumerPlugin"
        }
        register("nativeZxcvbnConsumer") {
            id = "keyguard.native-zxcvbn-consumer"
            implementationClass =
                "com.artemchep.keyguard.buildplugins.cargo.NativeZxcvbnConsumerPlugin"
        }
        register("cryptoDependencyPolicy") {
            id = "keyguard.crypto-dependency-policy"
            implementationClass = "com.artemchep.keyguard.buildplugins.nativecrypto.CryptoDependencyPolicyPlugin"
        }
        register("composeFree") {
            id = "keyguard.compose-free"
            implementationClass = "com.artemchep.keyguard.buildplugins.architecture.ComposeFreePlugin"
        }
        register("wearDependencyCheck") {
            id = "keyguard.wear-dependency-check"
            implementationClass =
                "com.artemchep.keyguard.buildplugins.optionalfeatures.WearDependencyCheckPlugin"
        }
        register("detektCustomRules") {
            id = "keyguard.detekt-custom-rules"
            implementationClass = "com.artemchep.keyguard.buildplugins.detekt.DetektCustomRulesPlugin"
        }
    }
}

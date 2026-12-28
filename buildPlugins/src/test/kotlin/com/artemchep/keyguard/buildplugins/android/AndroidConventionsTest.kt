package com.artemchep.keyguard.buildplugins.android

import com.artemchep.keyguard.buildplugins.fixtureGradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AndroidConventionsTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun preservesApplicationOverridesAndSigning() {
        val projectDir = temporaryFolder.newFolder("android-conventions")
        projectDir.resolve("settings.gradle.kts").writeText(
            """
            rootProject.name = "android-conventions-test"
            include(":phone", ":wear", ":library", ":benchmark", ":client")
            dependencyResolutionManagement {
                repositories { google(); mavenCentral() }
                versionCatalogs {
                    create("libs") {
                        version("jdk", "21")
                        version("androidCompileSdk", "37")
                        version("androidCompileSdkMinor", "1")
                        version("androidMinSdk", "26")
                        version("androidTargetSdk", "37")
                        version("androidNdk", "27.0.12077973")
                        version("appVersionName", "1.0.0")
                        version("appVersionCode", "1")
                        library("android-desugarjdklibs", "com.android.tools", "desugar_jdk_libs").version("2.1.5")
                        library("androidx-test-orchestrator", "androidx.test", "orchestrator").version("1.6.1")
                    }
                }
            }
            """.trimIndent(),
        )
        writeModule(projectDir, "phone/build.gradle.kts", productionApplication())
        writeModule(projectDir, "wear/build.gradle.kts", productionApplication())
        writeSigningProperties(projectDir, "phone", "qa")
        writeSigningProperties(projectDir, "phone", "release")
        writeSigningProperties(projectDir, "wear", "qa")
        // In Groovy, which compiles in a fraction of the time that Kotlin takes.
        writeModule(projectDir, "library/build.gradle", library())
        writeModule(projectDir, "benchmark/build.gradle", benchmark())
        writeModule(projectDir, "client/build.gradle", client())
        val result = fixtureGradleRunner(projectDir, "verifyConventions").build()
        listOf("phone", "wear", "library", "benchmark", "client").forEach { module ->
            assertEquals(TaskOutcome.SUCCESS, result.task(":$module:verifyConventions")?.outcome)
        }
    }

    private fun writeModule(root: File, path: String, script: String) {
        root.resolve(path).apply { parentFile.mkdirs() }.writeText(script)
    }

    private fun writeSigningProperties(root: File, module: String, signing: String) {
        root.resolve("$module/keyguard-$signing.properties").writeText(
            """
            key_alias=$module-$signing-alias
            password_store=$module-$signing-key-password
            password_key=$module-$signing-store-password
            """.trimIndent(),
        )
    }

    /**
     * The phone and the Wear application, word for word the same, so Gradle compiles the script once.
     * The Wear one overrides the minimum SDK and has no release signing.
     */
    private fun productionApplication(): String {
        val jvmChecks = jvmAssertions(minSdk = "if (wear) 30 else 26")
        return """
        import com.android.build.api.variant.Variant
        import com.artemchep.keyguard.buildplugins.android.configureKeyguardApplication

        plugins {
            id("keyguard.android-application")
        }
        val module = project.name
        val wear = module == "wear"
        android {
            configureKeyguardApplication(project)
            namespace = "test." + module
            defaultConfig {
                applicationId = "test." + module
                minSdk = if (wear) 30 else 26
                versionCode = 42
                versionName = "1.2.3"
            }
        }
        val applicationVariants = mutableListOf<Variant>()
        androidComponents.onVariants { applicationVariants.add(it) }
        tasks.register("verifyConventions") {
            doLast {
                $jvmChecks
                check(android.defaultConfig.targetSdk == 37)
                check(android.defaultConfig.applicationId == "test." + module)
                check(android.defaultConfig.versionCode == 42)
                check(android.defaultConfig.versionName == "1.2.3")
                check(android.defaultConfig.testInstrumentationRunnerArguments["clearPackageData"] == "true")
                check(android.testOptions.execution == "androidx_test_orchestrator")
                check(android.defaultConfig.vectorDrawables.useSupportLibrary == true)
                check(android.bundle.language.enableSplit == false)
                check(android.buildFeatures.buildConfig == true)
                check(android.compileOptions.isCoreLibraryDesugaringEnabled)
                check(configurations.getByName("coreLibraryDesugaring").dependencies.single().name == "desugar_jdk_libs")
                check(configurations.getByName("androidTestUtil").dependencies.single().name == "orchestrator")
                check(android.flavorDimensions == listOf("accountManagement"))
                check(android.productFlavors.names == setOf("none", "playStore"))
                check(applicationVariants.size == 4)
                applicationVariants.forEach { variant ->
                    val flavor = variant.productFlavors.single { it.first == "accountManagement" }.second
                    val analytics = checkNotNull(variant.buildConfigFields).get().getValue("ANALYTICS")
                    check(analytics.type == "boolean")
                    check(analytics.value == (flavor == "playStore").toString())
                }
                val debugSigning = android.signingConfigs.getByName("debug")
                check(debugSigning.storeFile == file("keyguard-qa.keystore"))
                check(debugSigning.keyAlias == module + "-qa-alias")
                check(debugSigning.keyPassword == module + "-qa-key-password")
                check(debugSigning.storePassword == module + "-qa-store-password")
                val releaseSigning = android.signingConfigs.getByName("release")
                check(releaseSigning.storeFile == file("keyguard-release.keystore"))
                check(releaseSigning.keyAlias == (if (wear) null else module + "-release-alias"))
                check(releaseSigning.keyPassword == (if (wear) null else module + "-release-key-password"))
                check(releaseSigning.storePassword == (if (wear) null else module + "-release-store-password"))
                val release = android.buildTypes.getByName("release")
                check(release.signingConfig == releaseSigning)
                check(release.isMinifyEnabled && release.isShrinkResources)
                check(release.proguardFiles == listOf(
                    android.getDefaultProguardFile("proguard-android-optimize.txt"),
                    file("../common/proguard-rules.pro"),
                    file("proguard-rules.pro"),
                ))
                check(android.buildTypes.getByName("debug").applicationIdSuffix == ".debug")
                check(android.testBuildType == "debug")
            }
        }
        """.trimIndent()
    }

    private fun library(): String {
        val jvmChecks = jvmAssertions()
        return """
        import com.artemchep.keyguard.buildplugins.android.AndroidApplicationDefaultsKt
        plugins {
            id 'keyguard.android-library'
        }
        android {
            namespace = 'test.library'
            testOptions.targetSdk = 37
        }
        AndroidApplicationDefaultsKt.accountManagementFlavors(android, false)
        def check(condition) { assert condition }
        tasks.register('verifyConventions') {
            doLast {
                $jvmChecks
                check(android.testOptions.targetSdk == 37)
                check(android.productFlavors.names == ['none', 'playStore'] as Set)
                check(android.buildFeatures.buildConfig != true)
                check(android.buildTypes.names == ['debug', 'release'] as Set)
                check(!android.compileOptions.coreLibraryDesugaringEnabled)
                check(android.signingConfigs.findByName('release') == null)
            }
        }
        """.trimIndent()
    }

    private fun benchmark(): String {
        val jvmChecks = jvmAssertions()
        return """
        import com.artemchep.keyguard.buildplugins.android.AndroidApplicationDefaultsKt
        plugins {
            id 'keyguard.android-test'
        }
        android {
            namespace = 'test.benchmark'
            targetProjectPath = ':phone'
        }
        AndroidApplicationDefaultsKt.accountManagementFlavors(android, false)
        def check(condition) { assert condition }
        tasks.register('verifyConventions') {
            doLast {
                $jvmChecks
                check(android.defaultConfig.targetSdk == 37)
                check(android.targetProjectPath == ':phone')
                check(android.productFlavors.names == ['none', 'playStore'] as Set)
                check(android.buildFeatures.buildConfig != true)
                check(!android.compileOptions.coreLibraryDesugaringEnabled)
            }
        }
        """.trimIndent()
    }

    private fun client(): String {
        val jvmChecks = jvmAssertions(minSdk = "30")
        return """
        import com.artemchep.keyguard.buildplugins.android.AndroidApplicationDefaultsKt
        plugins {
            id 'keyguard.android-application'
        }
        def check(condition) { assert condition }
        check(!android.compileOptions.coreLibraryDesugaringEnabled)
        android {
            namespace = 'test.client'
            defaultConfig {
                applicationId = 'test.client'
                minSdk = 30
                testInstrumentationRunnerArguments['notAnnotation'] = 'test.SlowTest'
            }
        }
        AndroidApplicationDefaultsKt.enableCoreLibraryDesugaring(android, project)
        tasks.register('verifyConventions') {
            doLast {
                $jvmChecks
                check(android.defaultConfig.targetSdk == 37)
                check(android.productFlavors.isEmpty())
                check(android.defaultConfig.testInstrumentationRunnerArguments == [notAnnotation: 'test.SlowTest'])
                check(android.buildFeatures.buildConfig != true)
                check(android.signingConfigs.findByName('release') == null)
                check(!android.buildTypes.getByName('release').minifyEnabled)
                check(android.compileOptions.coreLibraryDesugaringEnabled)
                check(configurations.getByName('androidTestUtil').dependencies.isEmpty())
            }
        }
        """.trimIndent()
    }

    /** Checks that read the same in Kotlin and in Groovy. */
    private fun jvmAssertions(minSdk: String = "26"): String =
        """
        check(android.compileSdk == 37)
        check(android.compileSdkMinor == 1)
        check(android.defaultConfig.minSdk == ($minSdk))
        check(android.defaultConfig.testInstrumentationRunner == "androidx.test.runner.AndroidJUnitRunner")
        check(android.compileOptions.sourceCompatibility.toString() == "21")
        check(android.compileOptions.targetCompatibility.toString() == "21")
        check(kotlin.compilerOptions.jvmTarget.get().target == "21")
        check(!pluginManager.hasPlugin("org.jetbrains.kotlin.android"))
        """.trimIndent()
}

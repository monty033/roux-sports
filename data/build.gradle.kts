import java.time.Duration

plugins {
    alias(libs.plugins.kotlin.jvm)
    kotlin("plugin.serialization")
    alias(libs.plugins.android.lint)
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        jvmTarget.set(
            org.jetbrains.kotlin.gradle.dsl.JvmTarget
                .fromTarget(libs.versions.jvmTarget.get()),
        )
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

lint {
    abortOnError = true
    warningsAsErrors = true
    // Catalog pins are deliberate and reviewed; dependency currency is handled by deciding
    // to bump versions in the catalog rather than failing a build. Disabling only these
    // two checks keeps the remaining lint checks enforcing correctness issues as errors.
    disable += setOf("GradleDependency", "NewerVersionAvailable")
}

dependencies {
    api(project(":domain"))

    implementation(libs.ktor.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.datetime)
    implementation(libs.okio)
    implementation(libs.androidx.datastore.preferences.core)

    testImplementation(libs.junit)
    testImplementation(libs.ktor.client.mock)
    testImplementation(libs.okio.fakefilesystem)
    implementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    testImplementation(libs.kotlin.compiler.embeddable)
}

// Protect the same compiler lock against android.* as :domain (G4).
val verifyNoAndroidOnClasspath =
    tasks.register("verifyNoAndroidOnClasspath") {
        group = "verification"
        description = "Verifies that Android platform jars cannot enable android.* references."
        // Configuration cache restores configuration providers as file-collection providers.
        val compileClasspath: Provider<out FileCollection> = configurations.compileClasspath
        doLast {
            val androidJars =
                compileClasspath.get().files.filter {
                    it.name == "android.jar" || (it.name.startsWith("android-") && it.name.endsWith(".jar"))
                }
            check(androidJars.isEmpty()) {
                "Android platform jar(s) on :data compileClasspath: ${androidJars.joinToString { it.absolutePath }}. " +
                    "The G4 guard relies on android.* being uncompilable here; an Android jar on this classpath " +
                    "silently disables the lock."
            }
        }
    }

tasks.check {
    dependsOn(verifyNoAndroidOnClasspath)
}

tasks.withType<Test>().configureEach {
    // A hung test must fail its own task instead of holding the single CI runner until the runner's
    // three-hour limit kills the job; the workflow's timeout-minutes never fired for a teardown hang.
    // Fifteen minutes is more than three times the four-and-a-half-minute run on CI.
    timeout.set(Duration.ofMinutes(15))
    systemProperty("roux.rootDir", rootDir.absolutePath)
}

import org.gradle.api.tasks.PathSensitivity
import java.io.File
import java.time.Duration

plugins {
    alias(libs.plugins.kotlin.jvm)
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
    // kotlinx-coroutines is multiplatform, so observing flows does not tie :domain to Android or the JVM.
    // It is a real dependency rather than a transitive one: the contract itself declares Flow now.
    implementation(libs.kotlinx.coroutines.core)
    // kotlinx-datetime is multiplatform too: the league day is a civil-date question, not an Android one.
    implementation(libs.kotlinx.datetime)
    testImplementation(libs.junit)
    testImplementation(libs.kotlin.compiler.embeddable)
}

// Protect G4's compiler lock against android.*; :data must adopt this check when S0.6 creates it.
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
                "Android platform jar(s) on :domain compileClasspath: ${androidJars.joinToString { it.absolutePath }}. " +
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
    // NetworkHostAuditTest reads every module's src/main at runtime, which is invisible to this task's declared
    // inputs: without these, Gradle would report the test UP-TO-DATE and a new host could land with a green run.
    inputs
        .files(
            rootDir
                .listFiles()
                .orEmpty()
                .filter { it.isDirectory }
                .map { File(it, "src/main") }
                .filter { it.isDirectory },
        ).withPropertyName("auditedMainSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}

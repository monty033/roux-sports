import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import java.time.Duration
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.roborazzi)
}

// Release signing reads a gitignored keystore.properties when one is present. Without it the release
// build stays unsigned, so a release APK can be built and audited on a machine that holds no key, and
// the secrets themselves never live in the repository.
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties =
    Properties().apply {
        if (keystorePropertiesFile.exists()) {
            keystorePropertiesFile.inputStream().use { load(it) }
        }
    }

android {
    namespace = "net.montycasa.roux"
    compileSdk =
        libs.versions.compileSdk
            .get()
            .toInt()

    defaultConfig {
        applicationId = "net.montycasa.roux"
        // The published version. Bumping these is a release decision, not a side effect of a feature branch.
        versionCode = 202611171
        versionName = "2026.11.17.1"
        minSdk =
            libs.versions.minSdk
                .get()
                .toInt()
        targetSdk =
            libs.versions.targetSdk
                .get()
                .toInt()
    }

    buildFeatures {
        compose = true
        // The About section reads VERSION_NAME from BuildConfig so the screen cannot disagree with the APK.
        buildConfig = true
    }

    signingConfigs {
        // Only when the developer's gitignored keystore.properties is present; otherwise there is no release
        // signing config at all and assembleRelease writes app-release-unsigned.apk.
        if (keystorePropertiesFile.exists()) {
            create("release") {
                storeFile = file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        // The published build: minified and resource-shrunk, signed with the release key when one is
        // configured. Nothing that needs a keystore happens here; scripts/check-release-signing.sh proves
        // both the unsigned and the signed path.
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }

        // Device performance testing: the shipping code path with none of the debug runtime overhead that
        // makes every Compose scroll feel heavier than it will on a release build. Minification stays off
        // so this measures the runtime difference alone; R8 becomes its own reviewed step.
        // Signed with the debug key so it installs over the debug build - which is exactly why it must
        // never be published, and why it is not called "release".
        // The pre-release copy: the same app under its own package and label, so a round can be tried beside
        // the published release instead of replacing it. Android will not install a differently-signed build
        // over the release, and it should not: this way a test round cannot touch the favorites, alerts or
        // saved data of the app that is actually in use.
        // Unminified like `perf` so a device round measures behaviour and not R8, and signed with the debug
        // key like `perf`, which is exactly why it can never be published.
        create("dev") {
            initWith(getByName("release"))
            isMinifyEnabled = false
            isShrinkResources = false
            applicationIdSuffix = ".dev"
            versionNameSuffix = "-dev"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }

        create("perf") {
            initWith(getByName("release"))
            // initWith copies the release block, so these two must be pinned back off: otherwise R8 renames
            // the classes the device-verification step greps for in the dex, and a device round silently
            // stops measuring the unminified runtime it exists to compare.
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                // A unit test must never reach a real host. Every crest and team badge in the app is a network URL, so
                // a capture that can reach one records whatever the machine could reach that minute - a logo where
                // the host answered, an abbreviation where it did not - and the references in src/test/screenshots
                // were recorded without artwork. Pointing every request at a closed local port fails fast, the same
                // way on every machine and every run.
                it.systemProperty("http.proxyHost", "127.0.0.1")
                it.systemProperty("http.proxyPort", "1")
                it.systemProperty("https.proxyHost", "127.0.0.1")
                it.systemProperty("https.proxyPort", "1")
            }
        }
    }

    sourceSets.named("test") {
        // Exercise the captured corpus directly so app and data tests cannot drift apart.
        resources.directories += "../data/src/test/resources"
    }

    lint {
        // Abort the build on lint errors.
        abortOnError = true
        // Treat warnings as errors so they cannot accumulate silently.
        warningsAsErrors = true
        // Analyze dependencies too, where proprietary SDK risks actually live.
        checkDependencies = true
        // targetSdk is deliberately pinned in the catalog; bump it as a reviewed decision,
        // rather than in response to lint nagging about an older target.
        disable += "OldTargetApi"
        // Catalog pins are deliberate and reviewed; dependency currency is handled by deciding
        // to bump versions in the catalog rather than failing a build. Disabling only these
        // two checks keeps the remaining lint checks enforcing correctness issues as errors.
        disable += setOf("GradleDependency", "NewerVersionAvailable")
        // AGP 9.5.0 is the version to revisit, but it cannot be adopted yet: under it
        // :app:testDebugUnitTest fails before running a single test with
        // java.nio.file.NoSuchFileException on
        // app/build/test-results/testDebugUnitTest/binary/in-progress-results-generic.bin,
        // reproduced twice from a clean test-results directory. Suppress only the version nag; the
        // rest of lint still enforces correctness as errors.
        disable += "AndroidGradlePluginVersion"
    }

    dependenciesInfo {
        // This embeds SDK metadata that F-Droid's scanner flags and this app does not need.
        includeInApk = false
        includeInBundle = false
    }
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

dependencies {
    implementation(project(":data"))

    implementation(platform(libs.compose.bom))
    // Registers androidx.activity.ComponentActivity in the debug manifest so createComposeRule() has a
    // host activity under Robolectric. Debug-only: it is not on any shipped build's classpath, and the
    // release audit in S10.2 would catch it if it ever were.
    debugImplementation(platform(libs.compose.bom))
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    // The drawer's gear and the Teams row's star and bell are Material's own glyphs. This is the core
    // icon set, not the extended one: it ships all three and is a fraction of the size.
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.datastore.preferences.core)
    implementation(libs.ktor.client.okhttp)
    // AppContainer passes an okio Path to the preference store, whose constructor takes one; okio is
    // already on the runtime classpath through DataStore and Ktor, so this is a compile-time need only.
    implementation(libs.okio)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.datetime)
    implementation(libs.coil.compose)
    implementation(libs.coil.svg)
    implementation(libs.coil.network.ktor3)

    testImplementation(libs.junit)
    testImplementation(libs.ktor.client.mock)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.work.testing)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit.rule)
}

// A hung test must fail its own task instead of holding the single CI runner until the runner's
// three-hour limit kills the job; the workflow's timeout-minutes never fired for a teardown hang.
// Fifteen minutes is more than three times the four-and-a-half-minute run on CI.
tasks.withType<Test>().configureEach {
    timeout.set(Duration.ofMinutes(15))
}

tasks.matching { it.name == "testDebugUnitTest" }.configureEach {
    dependsOn(":domain:test", ":data:test")
}

abstract class VerifyNoProprietaryDeps : DefaultTask() {
    @get:Input
    abstract val coordinates: SetProperty<String>

    @get:Input
    abstract val unidentifiedArtifacts: SetProperty<String>

    @TaskAction
    fun verify() {
        val bannedGroups =
            setOf(
                // Google platform services and Firebase.
                "com.google.android.gms", // Google Play services.
                "com.google.firebase", // Firebase services.
                "com.google.android.play", // Google Play SDKs.
                // Attribution and measurement.
                "com.appsflyer", // AppsFlyer attribution.
                "com.adjust.sdk", // Adjust attribution.
                "com.kochava", // Kochava measurement.
                "io.branch", // Branch attribution and deep linking.
                "com.singular", // Singular attribution.
                "com.mparticle", // mParticle customer data collection.
                "com.tenjin", // Tenjin attribution.
                // Ad networks and mediation.
                "com.google.android.ads", // Google mobile ads.
                "com.google.ads", // Google advertising SDKs.
                "com.applovin", // AppLovin ads and mediation.
                "com.facebook.ads", // Facebook advertising.
                // Blocks the Facebook Android SDK and Audience Network wholesale: this app has no
                // Facebook login or sharing requirement and does not want their event collection.
                "com.facebook.android",
                "com.ironsource", // ironSource ads and mediation.
                "com.unity3d.ads", // Unity Ads.
                "com.vungle", // Vungle advertising.
                "com.chartboost", // Chartboost advertising.
                "com.inmobi", // InMobi advertising.
                "com.startapp", // StartApp advertising.
                "com.mopub", // MoPub ads and mediation (root covers com.mopub.mobileads).
                "com.tapjoy", // Tapjoy advertising.
                "com.adcolony", // AdColony advertising.
                "com.smaato", // Smaato advertising.
                // Analytics, telemetry and crash reporting.
                "com.facebook.appevents", // Facebook app event analytics.
                "com.flurry", // Flurry analytics.
                "com.mixpanel", // Mixpanel analytics.
                "com.segment", // Segment event collection.
                "com.amplitude", // Amplitude analytics.
                "com.braze", // Braze marketing automation and analytics.
                "com.posthog", // PostHog product analytics.
                "com.crashlytics", // Crashlytics crash reporting.
                // Datadog publishes its Android SDK under com.datadoghq, not com.datadog.
                "com.datadoghq", // Datadog RUM and telemetry.
                "io.sentry", // Sentry crash reporting and telemetry.
                "com.microsoft.appcenter", // Microsoft App Center analytics and crash reporting.
                "com.bugsnag", // Bugsnag crash reporting.
                "com.newrelic.agent", // New Relic telemetry.
                "com.optimizely", // Optimizely experimentation and analytics.
            )
        val resolvedCoordinates = coordinates.get().sorted()
        val violations =
            resolvedCoordinates.flatMap { coordinate ->
                val group = coordinate.substringBefore(':')
                bannedGroups
                    .filter { group == it || group.startsWith("$it.") }
                    .map { bannedGroup -> "$coordinate (matched banned group $bannedGroup)" }
            }
        violations.forEach { logger.error(it) }
        val unidentified = unidentifiedArtifacts.get().sorted()
        unidentified.forEach {
            logger.error(
                "VIOLATION: Runtime artifact '$it' has an origin that could not be resolved; " +
                    "it cannot be verified as free of proprietary code.",
            )
        }
        if (violations.isNotEmpty() || unidentified.isNotEmpty()) {
            throw GradleException(
                "Proprietary runtime dependency verification failed: " +
                    "${violations.size} banned group match(es), ${unidentified.size} unidentified runtime artifact(s).",
            )
        }
        logger.lifecycle("Verified ${resolvedCoordinates.size} runtime/probe coordinates: no proprietary dependencies.")
    }
}

val verifyNoProprietaryDeps =
    tasks.register<VerifyNoProprietaryDeps>("verifyNoProprietaryDeps") {
        group = "verification"
        description = "Rejects proprietary dependencies in the resolved debug and release runtime classpaths."
        // Map resolved artifacts to serializable task inputs; the action never captures Project
        // or Configuration, so the same check also runs when the configuration cache is reused.
        listOf("releaseRuntimeClasspath", "debugRuntimeClasspath").forEach { classpath ->
            coordinates.addAll(
                configurations.named(classpath).flatMap { it.incoming.artifacts.resolvedArtifacts }.map { artifacts ->
                    artifacts.mapNotNull { artifact ->
                        val component = artifact.id.componentIdentifier as? ModuleComponentIdentifier
                        component?.let { "${it.group}:${it.module}:${it.version}" }
                    }
                },
            )
            // A local file AAR/JAR has no module identity, so it cannot be matched against the
            // denylist. Collect it instead of dropping it, so it fails loudly rather than being
            // silently skipped - an artifact whose origin is unknown is not a verified one.
            unidentifiedArtifacts.addAll(
                configurations.named(classpath).flatMap { it.incoming.artifacts.resolvedArtifacts }.map { artifacts ->
                    artifacts
                        .filter { artifact ->
                            val component = artifact.id.componentIdentifier
                            component !is ModuleComponentIdentifier && component !is ProjectComponentIdentifier
                        }.map { it.file.absolutePath }
                },
            )
        }
        // Exercise the failure path without adding or downloading a real dependency.
        coordinates.addAll(
            providers.gradleProperty("roux.verifyDeps.probe").map { listOf(it) }.orElse(emptyList()),
        )
    }

tasks.named("preBuild") {
    dependsOn(verifyNoProprietaryDeps)
}

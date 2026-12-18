buildscript {
    dependencies {
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:${libs.versions.kotlin.get()}")
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.lint) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.spotless)
}

spotless {
    // Worktrees live under .worktrees/, inside this directory, so a plain glob reaches them and
    // formats another branch's working tree - which then fails this branch's own gate. They are
    // separate checkouts with their own gate; leave them alone.
    //
    // Do not add "**/build/**" here. targetExclude becomes its own file tree which the target is
    // subtracted from, so resolving the target walks it in full: "**/build/**" reads every file
    // under every build directory, and another task rewriting them (processTestResources) makes
    // that walk fail with "Could not read path '<build>/resources/test/....json'". A target that
    // starts with "**/" already excludes .git, .gradle and each project's build directory.
    val shared =
        listOf(
            ".worktrees/**",
        )
    kotlin {
        target("**/*.kt")
        targetExclude(shared)
        ktlint(libs.versions.ktlint.get())
    }
    kotlinGradle {
        target("**/*.kts")
        targetExclude(shared)
        ktlint(libs.versions.ktlint.get())
    }
}

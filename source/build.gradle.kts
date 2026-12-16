buildscript {
    dependencies {
        // AGP 9.5.3 pulls Kotlin 2.2.10, which still calls Gradle's deprecated setVisible.
        classpath(libs.kotlin.gradle.plugin)
    }
}

// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
    alias(libs.plugins.android.application) apply false
}
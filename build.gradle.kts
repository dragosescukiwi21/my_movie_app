buildscript {
    dependencies { classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21") }
}

plugins {
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
}

// Windows path limit: pass -PbuildRoot=C:/short/path when the project sits in a deep folder.
providers.gradleProperty("buildRoot").orNull?.let { root ->
    allprojects { layout.buildDirectory = file("$root/$name") }
}

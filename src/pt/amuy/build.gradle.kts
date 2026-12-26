import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Amuy"
    versionCode = 8
    contentWarning = ContentWarning.MIXED
    libVersion = "1.6"
    theme = "madara"

    source {
        lang = "pt-BR"
        baseUrl = "https://apenasmaisumyaoi.com"
    }
}

extensions.configure<com.android.build.api.dsl.ApplicationExtension> {
    sourceSets.named("test") {
        kotlin.srcDir("test")
    }
}

dependencies {
    testImplementation(libs.junit)
    testImplementation(libs.okhttp.core)
    testImplementation(libs.jsoup)
    testImplementation(libs.tachiyomi.lib.v16)
}

// Unit tests exercise source configuration without generated source metadata.
tasks.matching { it.name.startsWith("ksp") && it.name.contains("UnitTest") }.configureEach {
    enabled = false
}

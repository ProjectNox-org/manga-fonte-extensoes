import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "OniSaga"
    versionCode = 11
    contentWarning = ContentWarning.MIXED

    listOf("all", "en", "fr", "ja", "pt-BR", "pt", "es-419", "es").forEach {
        source {
            lang = it
            baseUrl = "https://onisaga.com"
        }
    }

    deeplink {
        host("onisaga.com")
        host("www.onisaga.com")
        path("/title/..*")
        path("/read/..*")
        path("/manga/..*")
    }
}

dependencies {
    implementation(project(":lib:i18n"))
    testImplementation(libs.junit)
    testImplementation(libs.bundles.common)
    testImplementation(libs.tachiyomi.lib.v16)
}

android {
    sourceSets.named("test") {
        kotlin.directories.add("test")
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

tasks.matching { it.name.startsWith("ksp") && it.name.contains("UnitTest") }.configureEach {
    enabled = false
}

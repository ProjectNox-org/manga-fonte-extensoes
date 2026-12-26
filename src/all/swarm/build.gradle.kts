import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Swarm"
    versionCode = 5
    contentWarning = ContentWarning.MIXED

    listOf("en", "es", "es-419", "fr", "id", "ko", "pl", "pt-BR", "ru", "th", "tr", "vi", "zh").forEach { langCode ->
        source {
            lang = langCode
            baseUrl = "https://swarm.ws"
        }
    }

    deeplink {
        path("/comic/..*")
    }
}

android {
    sourceSets.named("test") {
        kotlin.directories.add("test")
    }
}

dependencies {
    testImplementation(libs.junit)
    testImplementation(libs.bundles.common)
    testImplementation(libs.tachiyomi.lib.v16)
}

tasks.matching { it.name.startsWith("ksp") && it.name.contains("UnitTest") }.configureEach {
    enabled = false
}

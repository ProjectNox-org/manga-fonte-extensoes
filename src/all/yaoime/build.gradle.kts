import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Yaoi.me"
    versionCode = 7
    contentWarning = ContentWarning.NSFW

    listOf(
        "en", "ja", "zh", "vi", "id", "es", "ko", "pl", "tr", "fr", "it", "ru",
        "pt", "hu", "uk", "cs", "th", "ar", "es-419", "mn", "de", "fa", "pt-BR",
    ).forEach {
        source {
            lang = it
            baseUrl = "https://yaoi.me"
        }
    }

    deeplink {
        path("/series/..*")
        path("/chapter/..*")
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

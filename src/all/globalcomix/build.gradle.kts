import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "GlobalComix"
    versionCode = 5
    contentWarning = ContentWarning.MIXED

    listOf(
        "sq", "ar", "bg", "bn", "pt-BR", "zh-Hans", "cs", "de", "da", "el",
        "en", "es", "fa", "fi", "fil", "fr", "hi", "hu", "id", "it",
        "he", "ja", "ko", "ms", "nl", "pl", "pt", "ro",
        "ru", "sv", "sl", "ta", "th", "tr", "uk", "ur", "vi",
    ).forEach { langCode ->
        source {
            lang = langCode
            baseUrl = "https://globalcomix.com"
            when (langCode) {
                "sq" -> id = 3356591153022230079L
                "da" -> id = 5048347663546425663L
            }
        }
    }

    deeplink {
        host("globalcomix.com")
        path("/c/..*")
    }
}

android {
    sourceSets.named("test") {
        kotlin.directories.add("test")
    }
}

dependencies {
    implementation(project(":lib:i18n"))

    testImplementation(libs.junit)
    testImplementation(libs.bundles.common)
    testImplementation(libs.tachiyomi.lib.v16)
}

tasks.matching { it.name.startsWith("ksp") && it.name.contains("UnitTest") }.configureEach {
    enabled = false
}

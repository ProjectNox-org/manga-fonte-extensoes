import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Luscious"
    versionCode = 12
    contentWarning = ContentWarning.NSFW

    listOf("en", "ja", "es", "it", "de", "fr", "zh", "ko", "other", "th", "all", "pt-BR").forEach {
        source {
            lang = it
            if (it == "pt-BR") id = 5826725746643311801L
            baseUrl {
                mirrors(
                    "https://www.luscious.net",
                    "https://members.luscious.net",
                )
            }
        }
    }

    deeplink {
        path("/albums/..*")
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

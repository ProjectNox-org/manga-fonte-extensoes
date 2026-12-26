import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "YuriIsland"
    versionCode = 3
    contentWarning = ContentWarning.MIXED

    source {
        lang = "es"
        baseUrl = "https://yuri-island.com"
    }
}

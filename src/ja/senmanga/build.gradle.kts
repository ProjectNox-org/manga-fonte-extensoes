import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Sen Manga"
    versionCode = 3
    contentWarning = ContentWarning.MIXED

    source {
        lang = "ja"
        baseUrl = "https://raw.senmanga.com"
    }
}

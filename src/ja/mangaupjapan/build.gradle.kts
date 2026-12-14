import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Manga UP! (Japan)"
    versionCode = 3
    contentWarning = ContentWarning.SAFE

    source {
        lang = "ja"
        baseUrl = "https://www.manga-up.com"
    }
}

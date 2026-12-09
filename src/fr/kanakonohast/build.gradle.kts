import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Kana Konoha (unoriginal)"
    versionCode = 1
    contentWarning = ContentWarning.MIXED
    theme = "crunchyscanst"

    source {
        lang = "fr"
        baseUrl = "https://kana-konoha.st"
    }
}

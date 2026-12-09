import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "MeHentai"
    versionCode = 8
    contentWarning = ContentWarning.NSFW
    theme = "manhwaz"

    source {
        lang = "vi"
        baseUrl = "https://mehentai.live"
    }
}

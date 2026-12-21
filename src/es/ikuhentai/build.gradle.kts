import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Ikuhentai"
    versionCode = 4
    contentWarning = ContentWarning.NSFW

    source {
        lang = "es"
        baseUrl = "https://ikuhentai.net"
    }
}

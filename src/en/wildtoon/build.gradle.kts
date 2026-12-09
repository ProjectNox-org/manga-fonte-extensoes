import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Wildtoon"
    theme = "mangathemesia"
    versionCode = 1
    contentWarning = ContentWarning.NSFW

    source {
        baseUrl = "https://wildtoon.com"
        lang = "en"
    }
}

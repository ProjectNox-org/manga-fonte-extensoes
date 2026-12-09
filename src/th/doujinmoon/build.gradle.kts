import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Doujin Moon"
    versionCode = 2
    contentWarning = ContentWarning.NSFW
    theme = "mangathemesia"

    source {
        lang = "th"
        baseUrl = "https://doujinmoon.com"
    }
}

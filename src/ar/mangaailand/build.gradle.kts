import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Manga Ai Land"
    versionCode = 1
    contentWarning = ContentWarning.SAFE
    theme = "zeistmanga"

    source {
        lang = "ar"
        baseUrl = "https://manga-ai-land.blogspot.com"
    }
}

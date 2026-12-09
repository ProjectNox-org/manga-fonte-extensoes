import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Murim"
    versionCode = 3
    contentWarning = ContentWarning.SAFE
    theme = "zeistmanga"

    source {
        lang = "ar"
        baseUrl = "https://murim-manga.blogspot.com"
    }
}

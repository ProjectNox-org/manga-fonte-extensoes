import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Uchuujin Projects"
    versionCode = 4
    contentWarning = ContentWarning.MIXED
    theme = "mangathemesia"

    source {
        lang = "es"
        baseUrl = "https://uchuujinmangas.com"
    }
}

import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Akaza Scans"
    versionCode = 1
    contentWarning = ContentWarning.SAFE
    theme = "mangathemesia"

    source {
        lang = "en"
        baseUrl = "https://akazascans.org"
    }
}

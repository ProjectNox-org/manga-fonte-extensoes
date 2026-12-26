import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Arena Scans"
    versionCode = 2
    contentWarning = ContentWarning.MIXED
    theme = "mangathemesia"

    source {
        lang = "en"
        baseUrl = "https://arenascan.com"
    }
}

import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Lagoon Scans"
    versionCode = 3
    contentWarning = ContentWarning.SAFE
    theme = "mangathemesia"

    source {
        lang = "en"
        baseUrl = "https://lagoonscans.com"
    }
}

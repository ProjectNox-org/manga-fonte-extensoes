import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Assorted Scans"
    versionCode = 1
    contentWarning = ContentWarning.SAFE
    theme = "mangadventure"

    source {
        lang = "en"
        baseUrl = "https://assortedscans.com"
        id = 8088090686762347480L
    }
}

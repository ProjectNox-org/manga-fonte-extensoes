import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Dat-Gar Scan"
    versionCode = 2
    contentWarning = ContentWarning.SAFE
    theme = "zeistmanga"

    source {
        lang = "es"
        baseUrl = "https://datgarscanlation.blogspot.com"
    }
}

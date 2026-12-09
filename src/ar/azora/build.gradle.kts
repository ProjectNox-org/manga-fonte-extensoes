import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Azora"
    versionCode = 47
    contentWarning = ContentWarning.SAFE
    theme = "iken"

    source {
        baseUrl = "https://azorafly.com"
        lang = "ar"
        versionId = 2
    }
}

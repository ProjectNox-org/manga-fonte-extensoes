import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Goda"
    versionCode = 1
    contentWarning = ContentWarning.SAFE
    theme = "goda"

    source {
        lang = "en"
        baseUrl = "https://manhuascans.org"
    }
}

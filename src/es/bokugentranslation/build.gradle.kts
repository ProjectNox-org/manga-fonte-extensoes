import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "BokugenTranslation"
    versionCode = 20
    contentWarning = ContentWarning.SAFE
    theme = "mangathemesia"

    source {
        lang = "es"
        baseUrl = "https://bokugents.com"
    }
}

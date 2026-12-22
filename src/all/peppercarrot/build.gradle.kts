import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Pepper&Carrot"
    versionCode = 3
    contentWarning = ContentWarning.SAFE

    source {
        lang = "all"
        baseUrl = "https://www.peppercarrot.com"
    }
}

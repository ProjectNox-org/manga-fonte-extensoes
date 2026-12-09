import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Aarlas"
    versionCode = 4
    contentWarning = ContentWarning.MIXED
    theme = "zeistmanga"

    source {
        lang = "id"
        baseUrl = "https://www.arlas.online"
    }
}

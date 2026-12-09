import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Rackus"
    pkgName = "en.pmscans"
    versionCode = 8
    contentWarning = ContentWarning.SAFE
    theme = "mangathemesia"

    source {
        lang = "en"
        baseUrl = "https://rackusreads.com"
        versionId = 3
    }
}

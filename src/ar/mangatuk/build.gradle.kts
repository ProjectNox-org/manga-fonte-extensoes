import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "MangaTuk"
    versionCode = 3
    contentWarning = ContentWarning.MIXED

    source {
        lang = "ar"
        baseUrl = "https://mangatuk.com"
        versionId = 2
    }
}

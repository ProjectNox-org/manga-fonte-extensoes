import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Mangamo"
    versionCode = 12
    contentWarning = ContentWarning.SAFE

    source {
        lang = "en"
        baseUrl = "https://www.mangamo.com"
    }
}

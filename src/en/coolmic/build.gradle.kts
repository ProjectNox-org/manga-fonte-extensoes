import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Coolmic"
    versionCode = 7
    contentWarning = ContentWarning.MIXED

    source {
        lang = "en"
        baseUrl = "https://coolmic.me"
    }
}

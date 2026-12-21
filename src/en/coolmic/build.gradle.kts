import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Coolmic"
    versionCode = 6
    contentWarning = ContentWarning.MIXED

    source {
        lang = "en"
        baseUrl = "https://coolmic.me"
    }
}

import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "War For Rayuba"
    versionCode = 7
    contentWarning = ContentWarning.SAFE

    source {
        lang = "en"
        baseUrl = "https://xrabohrok.github.io/WarMap/#/"
    }
}

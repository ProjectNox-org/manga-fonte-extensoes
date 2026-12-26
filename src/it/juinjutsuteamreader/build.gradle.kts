import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Juin Jutsu Team Reader"
    versionCode = 4
    contentWarning = ContentWarning.SAFE
    theme = "foolslide"

    source {
        lang = "it"
        baseUrl = "https://www.juinjutsureader.ovh"
    }
}

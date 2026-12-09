import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "NIFTeam"
    versionCode = 2
    contentWarning = ContentWarning.SAFE
    theme = "foolslide"

    source {
        lang = "it"
        baseUrl = "https://read-nifteam.info"
    }
}

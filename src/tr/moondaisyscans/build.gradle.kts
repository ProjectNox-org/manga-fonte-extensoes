import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Moon Daisy Scans"
    versionCode = 8
    contentWarning = ContentWarning.NSFW
    theme = "mangathemesia"

    source {
        lang = "tr"
        baseUrl = "https://moondaisyscans.xyz"
    }
}

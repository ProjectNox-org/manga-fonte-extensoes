import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "TuttoAnimeManga"
    versionCode = 6
    contentWarning = ContentWarning.SAFE
    theme = "pizzareader"

    source {
        lang = "it"
        baseUrl = "https://tuttoanimemanga.net"
    }
}

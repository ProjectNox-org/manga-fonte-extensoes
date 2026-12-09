import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Coffee Manga (Unoriginal)"
    theme = "imperiomanhwa"
    versionCode = 57
    contentWarning = ContentWarning.MIXED

    source {
        baseUrl = "https://coffeemanga.net"
        lang = "en"
    }
}

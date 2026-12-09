import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Read One Piece Manga Online"
    versionCode = 1
    contentWarning = ContentWarning.SAFE
    theme = "mangacatalog"

    source {
        lang = "en"
        baseUrl = "https://ww13.readonepiece.com"
    }
}

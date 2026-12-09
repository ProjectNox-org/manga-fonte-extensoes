import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "DocTruyen5s"
    versionCode = 1
    contentWarning = ContentWarning.SAFE
    theme = "liliana"

    source {
        lang = "vi"
        baseUrl = "https://manga.io.vn"
    }
}

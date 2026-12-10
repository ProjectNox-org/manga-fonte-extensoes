import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Read Comics Online"
    versionCode = 4
    contentWarning = ContentWarning.SAFE
    theme = "mmrcms"

    source {
        lang = "en"
        baseUrl = "https://readcomicsonline.ru"
    }
}

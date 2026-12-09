import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Manhwa List"
    versionCode = 9
    contentWarning = ContentWarning.SAFE
    theme = "mangathemesia"

    source {
        lang = "id"
        baseUrl = "https://m1.manhwalist.my.id"
    }
}

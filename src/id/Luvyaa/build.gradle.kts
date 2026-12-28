import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Luvyaa"
    versionCode = 8
    contentWarning = ContentWarning.MIXED
    theme = "mangathemesia"

    source {
        lang = "id"
        baseUrl {
            custom("https://v6.luvyaa.co")
        }
    }
}

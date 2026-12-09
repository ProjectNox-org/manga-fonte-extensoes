import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Dark Room Fansub"
    versionCode = 3
    contentWarning = ContentWarning.NSFW
    theme = "zeistmanga"

    source {
        lang = "es"
        baseUrl = "https://lector-darkroomfansub.blogspot.com"
    }
}

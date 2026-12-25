import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "ManhwaDesu"
    versionCode = 17
    contentWarning = ContentWarning.NSFW
    theme = "mangathemesia"

    source {
        lang = "id"
        baseUrl {
            custom("https://manhwadesu.email")
        }
    }
}

import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "InkStory"
    versionCode = 2
    contentWarning = ContentWarning.SAFE
    theme = "inkstory"

    source {
        lang = "ru"
        baseUrl = "https://inkstory.net"
        versionId = 2
    }
}

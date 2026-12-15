import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Manwa"
    versionCode = 5
    contentWarning = ContentWarning.MIXED

    source {
        name = "漫蛙"
        lang = "zh"
        baseUrl {
            custom("https://manwa.me")
        }
    }
}

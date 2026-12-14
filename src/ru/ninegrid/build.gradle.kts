import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "NineGrid"
    versionCode = 3
    contentWarning = ContentWarning.SAFE

    source {
        baseUrl {
            custom("https://9grid.cc")
        }
        lang = "ru"
    }
}

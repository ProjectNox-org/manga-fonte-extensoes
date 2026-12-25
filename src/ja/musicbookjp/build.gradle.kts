import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Music Book Japan"
    versionCode = 7
    contentWarning = ContentWarning.MIXED

    source {
        baseUrl = "https://music-book.jp"
        lang = "ja"
    }
}

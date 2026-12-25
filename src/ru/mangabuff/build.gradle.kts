import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "MangaBuff"
    versionCode = 10
    contentWarning = ContentWarning.MIXED

    source {
        lang = "ru"
        baseUrl = "https://mangabuff.ru"
    }

    deeplink {
        host("mangabuff.ru")
        path("/manga/..*")
    }
}

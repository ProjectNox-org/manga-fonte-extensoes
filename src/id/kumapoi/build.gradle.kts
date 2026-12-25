import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "KumaPoi"
    versionCode = 9
    contentWarning = ContentWarning.NSFW

    source {
        lang = "id"
        baseUrl = "https://kumapoi.cc"
    }

    deeplink {
        path("/manga/..*")
        path("/read/..*")
    }
}

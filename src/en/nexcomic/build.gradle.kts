import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "NexComic"
    versionCode = 5
    contentWarning = ContentWarning.MIXED

    source {
        lang = "en"
        baseUrl = "https://nexcomic.com"
    }

    deeplink {
        path("/series/..*")
    }
}

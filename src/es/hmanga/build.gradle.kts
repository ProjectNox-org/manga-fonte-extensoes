import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "HManga"
    versionCode = 3
    contentWarning = ContentWarning.NSFW

    source {
        lang = "es"
        baseUrl = "https://hmanga.asia"
    }

    deeplink {
        path("/..*")
    }
}

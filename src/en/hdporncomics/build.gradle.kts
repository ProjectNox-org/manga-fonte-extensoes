import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "HD Porn Comics"
    versionCode = 3
    contentWarning = ContentWarning.NSFW

    source {
        lang = "en"
        baseUrl = "https://hdporncomics.com"
    }

    deeplink {
        path("/..*")
    }
}

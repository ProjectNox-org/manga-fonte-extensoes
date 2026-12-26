import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Manga Tepesi"
    versionCode = 3
    contentWarning = ContentWarning.MIXED

    source {
        lang = "tr"
        baseUrl = "https://mangatepesi.com"
    }

    deeplink {
        path("/manga/..*")
    }
}

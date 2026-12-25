import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Manga-shi"
    versionCode = 55
    contentWarning = ContentWarning.MIXED

    source {
        lang = "ru"
        baseUrl = "https://manga-shi.org"
    }

    deeplink {
        path("/manga/..*")
    }
}

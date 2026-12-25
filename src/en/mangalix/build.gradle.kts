import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "MangaLix"
    versionCode = 7
    contentWarning = ContentWarning.MIXED

    source {
        lang = "en"
        baseUrl = "https://mangalix.com"
    }

    deeplink {
        path("/manga/..*")
    }
}

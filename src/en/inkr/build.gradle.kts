import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "INKR"
    versionCode = 8
    contentWarning = ContentWarning.MIXED

    source {
        baseUrl = "https://comics.inkr.com"
        lang = "en"
    }

    deeplink {
        path("/title/..*")
    }
}

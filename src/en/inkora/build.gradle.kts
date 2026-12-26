import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Inkora"
    versionCode = 4
    contentWarning = ContentWarning.MIXED

    source {
        lang = "en"
        baseUrl = "https://inkora.spacely.tech"
    }

    deeplink {
        path("/title/..*")
        path("/manhwa/..*")
    }
}

import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "ManhwaZ"
    versionCode = 46
    contentWarning = ContentWarning.MIXED

    source {
        lang = "en"
        baseUrl = "https://manhwaz.cc"
    }

    deeplink {
        path("/webtoon/..*")
    }
}

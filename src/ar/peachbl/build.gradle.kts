import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Peach BL"
    versionCode = 4
    contentWarning = ContentWarning.MIXED

    source {
        lang = "ar"
        baseUrl = "https://peach-bl.com"
    }

    deeplink {
        path("/webtoon/..*")
        path("/chapter/..*")
    }
}

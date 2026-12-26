import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Black Army"
    versionCode = 1
    contentWarning = ContentWarning.MIXED

    source {
        lang = "fr"
        baseUrl = "https://blackarmy.fr"
    }

    deeplink {
        path("/manga/..*")
        path("/chapitre/..*")
    }
}

import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Rinko Comics"
    versionCode = 5
    contentWarning = ContentWarning.SAFE

    source {
        lang = "en"
        baseUrl = "https://rinkocomics.com"
    }

    deeplink {
        path("/comic/..*")
        path("/chapter/..*")
    }
}

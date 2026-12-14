import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Plot Twist No Fansub"
    versionCode = 3
    contentWarning = ContentWarning.MIXED

    source {
        lang = "es"
        baseUrl = "https://plotnofansub.com"
    }

    deeplink {
        path("/manga/..*")
    }
}

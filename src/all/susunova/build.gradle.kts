import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Susunova"
    versionCode = 3
    contentWarning = ContentWarning.NSFW

    source {
        lang = "all"
        baseUrl = "https://susunova.xyz"
    }

    deeplink {
        path("/manga/..*")
    }
}

import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "DesireScans"
    versionCode = 4
    contentWarning = ContentWarning.NSFW

    source {
        lang = "en"
        baseUrl = "https://desirescans.com"
    }

    deeplink {
        path("/series/comic/..*")
    }
}

import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Kusowanka"
    versionCode = 3
    contentWarning = ContentWarning.NSFW

    source {
        lang = "all"
        baseUrl = "https://kusowanka.com"
    }

    deeplink {
        path("/..*")
    }
}

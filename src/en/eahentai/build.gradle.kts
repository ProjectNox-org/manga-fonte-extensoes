import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "EAHentai"
    versionCode = 3
    contentWarning = ContentWarning.NSFW

    source {
        lang = "en"
        baseUrl = "https://eahentai.com"
    }

    deeplink {
        path("/a/..*")
    }
}

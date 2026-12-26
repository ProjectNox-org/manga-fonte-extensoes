import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "BR Yaoi"
    versionCode = 3
    contentWarning = ContentWarning.NSFW

    source {
        lang = "pt-BR"
        baseUrl = "https://bryaoi.com"
    }

    deeplink {
        path("/yaoi/..*")
        path("/ler/..*")
    }
}

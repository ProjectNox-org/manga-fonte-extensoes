import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "LeerManhwas"
    versionCode = 3
    contentWarning = ContentWarning.NSFW
    theme = "yiimanga"

    source {
        baseUrl = "https://leermanhwas.com"
        lang = "es"
    }

    deeplink {
        path("/manhwa/..*")
    }
}

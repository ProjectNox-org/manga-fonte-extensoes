import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "LeerMangaEsp"
    versionCode = 4
    contentWarning = ContentWarning.MIXED

    source {
        lang = "es"
        baseUrl = "https://mangalect.org"
    }

    deeplink {
        path("/info/..*")
        path("/lectura/..*")
    }
}

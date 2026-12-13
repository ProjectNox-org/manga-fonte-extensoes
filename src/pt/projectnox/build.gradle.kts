import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Project Nox"
    versionCode = 2
    contentWarning = ContentWarning.MIXED
    libVersion = "1.6"

    source {
        baseUrl = "https://projectnox.org"
        lang = "pt-BR"
    }

    deeplink {
        path("/obra/..*")
        path("/ler/..*")
    }
}

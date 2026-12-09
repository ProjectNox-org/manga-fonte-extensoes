import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Verdinha"
    versionCode = 1
    contentWarning = ContentWarning.MIXED
    theme = "greenshit"

    source {
        lang = "pt-BR"
        baseUrl = "https://verdinha.wtf"
    }
}

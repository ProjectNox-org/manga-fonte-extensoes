import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "CrotPedia"
    versionCode = 1
    contentWarning = ContentWarning.NSFW
    theme = "zmanga"

    source {
        lang = "id"
        baseUrl = "https://crotpedia.net"
    }
}

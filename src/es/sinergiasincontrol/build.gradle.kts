import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Sinergia sin control"
    versionCode = 3
    contentWarning = ContentWarning.SAFE

    source {
        lang = "es"
        baseUrl = "https://sinergiasincontrol.blogspot.com"
    }

    deeplink {
        path("/")
        path("/..*/..*/..*.html")
    }
}

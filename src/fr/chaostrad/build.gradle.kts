import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "ChaosTrad"
    versionCode = 3
    contentWarning = ContentWarning.SAFE

    source {
        lang = "fr"
        baseUrl = "https://chaostrad.fr"
    }

    deeplink {
        host("chaostrad.fr")
        host("www.chaostrad.fr")
        path("/comics/..*")
    }
}

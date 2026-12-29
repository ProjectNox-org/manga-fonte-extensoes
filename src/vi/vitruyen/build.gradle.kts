import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "ViTruyen"
    versionCode = 4
    contentWarning = ContentWarning.SAFE

    source {
        lang = "vi"
        baseUrl {
            custom("https://vitruyen1.com")
        }
    }

    deeplink {
        path("/..*")
    }
}

import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Dokiraw"
    versionCode = 22
    contentWarning = ContentWarning.MIXED

    source {
        lang = "ja"
        baseUrl {
            custom("https://dokiraw.site")
        }
    }

    deeplink {
        path("/manga/..*")
    }
}

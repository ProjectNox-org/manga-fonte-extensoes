import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Mangakawaii"
    versionCode = 4
    contentWarning = ContentWarning.SAFE

    source {
        lang = "fr"
        baseUrl = "https://www.mangakawaii.fr"
    }

    deeplink {
        path("/manga/..*")
    }
}

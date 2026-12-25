import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Holy Scans"
    theme = "holytema"
    versionCode = 3
    contentWarning = ContentWarning.NSFW

    source {
        lang = "tr"
        baseUrl = "https://holyscans.com.tr"
    }

    deeplink {
        host("holyscans.com.tr")
        host("www.holyscans.com.tr")
        path("/manga/.*")
        path("/genre/..*")
    }
}

import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Kaizen Scan"
    versionCode = 2
    contentWarning = ContentWarning.NSFW
    theme = "keyoapp"

    source {
        lang = "en"
        baseUrl = "https://kaizenscan.com"
    }

    deeplink {
        path("/..*")
    }
}

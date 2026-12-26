import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Team Shadowi"
    versionCode = 7
    contentWarning = ContentWarning.MIXED

    source {
        lang = "en"
        baseUrl = "https://www.teamshadowi.org"
    }

    deeplink {
        path("/series/..*")
    }
}

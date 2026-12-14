import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Holy Scans"
    versionCode = 3
    contentWarning = ContentWarning.NSFW

    source {
        lang = "tr"
        baseUrl = "https://holyscans.com.tr"
    }
}

import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Revival Scans"
    versionCode = 4
    contentWarning = ContentWarning.NSFW

    source {
        lang = "en"
        baseUrl = "https://www.revivalscans.com"
    }
}

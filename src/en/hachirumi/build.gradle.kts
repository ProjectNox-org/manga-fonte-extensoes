import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Hachirumi"
    versionCode = 1
    contentWarning = ContentWarning.MIXED
    theme = "guya"

    source {
        lang = "en"
        baseUrl = "https://hachirumi.com"
    }
}

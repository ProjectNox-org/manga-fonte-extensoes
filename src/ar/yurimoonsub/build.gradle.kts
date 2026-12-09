import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Yuri Moon Sub"
    versionCode = 3
    contentWarning = ContentWarning.NSFW
    theme = "zeistmanga"

    source {
        lang = "ar"
        baseUrl = "https://yurimoonsub.blogspot.com"
    }
}

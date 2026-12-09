import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "LepoyTL"
    versionCode = 4
    contentWarning = ContentWarning.SAFE
    theme = "zeistmanga"

    source {
        lang = "id"
        baseUrl = "https://www.lepoytl.my.id"
    }
}

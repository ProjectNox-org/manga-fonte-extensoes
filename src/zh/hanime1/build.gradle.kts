import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Hanime1"
    versionCode = 3
    contentWarning = ContentWarning.NSFW

    source {
        lang = "zh"
        name = "Hanime1.me"
        baseUrl = "https://hanimeone.me"
    }
}

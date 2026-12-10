import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "HentaiThai"
    versionCode = 3
    contentWarning = ContentWarning.NSFW
    theme = "hentaithai"

    source {
        lang = "th"
        baseUrl = "https://hentaithai.com"
    }
}

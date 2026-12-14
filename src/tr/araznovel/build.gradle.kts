import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "ArazNovel"
    versionCode = 3
    contentWarning = ContentWarning.SAFE

    source {
        lang = "tr"
        baseUrl = "https://manga.araznovel.com"
        versionId = 2
    }
}

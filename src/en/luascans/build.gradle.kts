import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Lua Scans"
    versionCode = 21
    contentWarning = ContentWarning.SAFE
    theme = "heancms"

    source {
        lang = "en"
        baseUrl = "https://luacomic.org"
        // Moved from Keyoapp to HeanCms
        versionId = 3
    }
}

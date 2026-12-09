import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Monochrome Custom"
    versionCode = 1
    contentWarning = ContentWarning.SAFE
    theme = "monochrome"

    source {
        lang = "en"
        baseUrl {
            custom("https://monochromecms.netlify.app")
        }
    }
}

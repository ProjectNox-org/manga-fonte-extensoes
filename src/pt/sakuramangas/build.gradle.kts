import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Sakura Mangás"
    versionCode = 8
    contentWarning = ContentWarning.NSFW

    source {
        lang = "pt-BR"
        baseUrl = "https://sakuramangas.org"
    }

    deeplink {
        path("/obras/..*")
    }
}

android {
    sourceSets.named("test") {
        kotlin.directories.add("test")
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(project(":lib:webviewpatch"))
    testImplementation(libs.junit)
    testImplementation(libs.bundles.common)
    testImplementation(libs.tachiyomi.lib.v16)
}

tasks.matching { it.name.startsWith("ksp") && it.name.contains("UnitTest") }.configureEach {
    enabled = false
}

import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Lura Toon"
    versionCode = 5
    libVersion = "1.6"
    contentWarning = ContentWarning.MIXED

    source {
        lang = "pt-BR"
        baseUrl = "https://luratoons.net"
        versionId = 2
    }

    deeplink {
        path("/..*")
    }
}

dependencies {
    implementation(project(":lib:imagedecoder"))
    testImplementation(libs.junit)
    testImplementation(libs.bundles.common)
    testImplementation(libs.tachiyomi.lib.v16)
}

android {
    sourceSets.named("test") {
        kotlin.directories.add("test")
    }
}

tasks.matching { it.name.startsWith("ksp") && it.name.contains("UnitTest") }.configureEach {
    enabled = false
}

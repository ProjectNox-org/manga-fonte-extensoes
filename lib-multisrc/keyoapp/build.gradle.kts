plugins {
    alias(kei.plugins.multisrc)
}

keiyoushi {
    baseVersionCode = 29
    libVersion = "1.6"
    deeplink {
        path("/series/..*")
    }
}

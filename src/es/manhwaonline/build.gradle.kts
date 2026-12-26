import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "ManhwaOnline"
    versionCode = -3
    contentWarning = ContentWarning.NSFW
    theme = "madara"

    source {
        lang = "es"
        baseUrl = "https://manhwa-online.com"
    }
}

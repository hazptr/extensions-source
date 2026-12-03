plugins {
    alias(kei.plugins.multisrc)
}

keiyoushi {
    baseVersionCode = 4
    libVersion = "1.6"
}

dependencies {
    api(project(":lib:cronet"))
    api(project(":lib:webviewpatch"))
}

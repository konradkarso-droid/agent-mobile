pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "UroborosMobile"
include(":app")
include(":gguf_lib")
include(":whisper_lib")
include(":tts_lib")

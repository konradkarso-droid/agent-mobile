plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

// По образцу gguf_lib: ccache — НЕОБЯЗАТЕЛЬНЫЙ ускоритель повторной
// сборки, включается только там, где заведомо установлен (USE_CCACHE=1
// на CI). Без него — обычная сборка, те же объектные файлы.
val useCcache = System.getenv("USE_CCACHE") == "1"

android {
    namespace = "com.uroboros.whisper_lib"
    compileSdk = 34

    ndkVersion = "27.3.13750724"

    defaultConfig {
        minSdk = 29

        consumerProguardFiles("consumer-rules.pro")

        externalNativeBuild {
            cmake {
                cppFlags("-std=c++17")
                arguments += listOf(
                    "-DANDROID_STL=c++_shared",
                    "-Wno-deprecated",
                    "-Wno-dev",
                )
                if (useCcache) {
                    arguments += listOf(
                        "-DCMAKE_C_COMPILER_LAUNCHER=ccache",
                        "-DCMAKE_CXX_COMPILER_LAUNCHER=ccache",
                    )
                }
                // Только устройство владельца (ARM): второй ABI в APK —
                // мёртвый вес, движок для эмулятора не собирается.
                abiFilters += listOf("arm64-v8a")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
                "consumer-rules.pro",
            )
        }
        debug {
            isMinifyEnabled = false
        }
    }

    externalNativeBuild {
        cmake {
            path("src/main/cpp/CMakeLists.txt")
            version = "3.31.4"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = false
    }
}

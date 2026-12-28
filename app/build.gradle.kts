import java.util.zip.ZipFile

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.kapt")
}
android {
    namespace = "com.uroboros"
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/project/CMakeLists.txt")
            version = "3.31.4"
        }
    }
    sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.dir("generated/project/assets"))
    compileSdk = 34
    // Правка 2026-12-17: тот же пин NDK, что у трёх нативных модулей. Без него
    // таск :app:stripReleaseDebugSymbols не находит llvm-strip (AGP ищет
    // свой дефолтный NDK, которого на машине сборки нет — 27.3 ставится только
    // ради externalNativeBuild библиотек) и сдаётся с тихим предупреждением:
    // "Unable to strip the following libraries, packaging them as they are".
    // Проверено первым release-прогоном CI (#1586): все шесть .so, включая
    // пресобранную libc++_shared.so, уехали в APK нестрипнутыми — 225 МБ
    // вместо ~65. Пин в app — не прихоть: именно прикладной модуль стрипает
    // и линкует итоговый APK, библиотечные модули свой NDK на этот шаг
    // не передают.
    ndkVersion = "27.3.13750724"
    defaultConfig {
        applicationId = "com.uroboros"
        minSdk = 29
        targetSdk = 34
        versionCode = 1
        versionName = "0.1"

        // Правка 2026-12-17: только ARM — и на уровне упаковки. abiFilters
        // библиотечных модулей (gguf_lib, whisper_lib, tts_lib) ограничивают их
        // externalNativeBuild, но НЕ содержимое их jniLibs: что попадает в
        // итоговый APK, решают фильтры прикладного модуля. Без этой строки
        // преbuilt libpdfium.so для x86_64 ехал в APK (6.6 МБ) единственной
        // библиотекой своего ABI — рядом с ней движка под x86_64 нет и быть
        // не может (сборка CMake — arm64-only с 2026-08-24). Эмулятор не
        // страдает: образы с API 29+ исполняют arm64-приложения через
        // системный слой трансляции, а нативный x86_64-движок уже не собирался.
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "uroboros_debug"
            keyAlias = "uroboros_debug_key"
            keyPassword = "uroboros_debug"
        }
    }
    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        // Правка 2026-12-17: release-варианта не было, CI публиковал debug —
        // 246 МБ APK, из которых ~177 МБ — DWARF-отладка нативных библиотек
        // (в debug AGP не стрипает .so, а тулчейн NDK добавляет -g всегда,
        // даже при форсированном CMAKE_BUILD_TYPE=Release) и ~20 МБ dex без
        // сжатия. Release делает и то, и другое: стрип и R8.
        //
        // Подпись — тот же debug-ключ. Это не небрежность, а путь обновления:
        // приложение, установленное из debug-сборки, обновляется на месте, без
        // удаления, и CI не нужны новые секреты. При смене ключа владельцу
        // устройства пришлось бы сносить данные агента (память, аудиты) вручную.
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    buildFeatures {
        viewBinding = true
    }
    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}
dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.0.4")
    implementation("org.jsoup:jsoup:1.24.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.github.crawler-commons:crawler-commons:1.6")
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("com.google.android.material:material:1.11.0")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    kapt("androidx.room:room-compiler:2.6.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.0")
    implementation(project(":gguf_lib"))
    implementation(project(":whisper_lib"))
    implementation(project(":tts_lib"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

// Независимая конфигурация только для рабочего компьютера. Компилятор не
// входит в зависимости приложения. Стенд и APK используют один разборщик.
val graphTools by configurations.creating
dependencies {
    add(graphTools.name, "org.jetbrains.kotlin:kotlin-compiler-embeddable:1.9.22")
    add(graphTools.name, "org.jetbrains.kotlin:kotlin-stdlib:1.9.22")
}
val buildProjectGraph by tasks.registering(Exec::class) {
    workingDir(rootDir)
    commandLine("bash", "tools/project-graph/build.sh")
    doFirst {
        environment("GRAPH_COMPILER_CP", graphTools.asPath)
        environment("JAVA_HOME", System.getProperty("java.home"))
    }
}
tasks.configureEach {
    if (name == "preBuild" || name.startsWith("configureCMake") ||
        name.startsWith("buildCMake") || (name.startsWith("merge") && name.endsWith("Assets"))) {
        dependsOn(buildProjectGraph)
    }
}
tasks.withType<Test>().configureEach {
    dependsOn(buildProjectGraph)
    systemProperty("java.library.path", rootProject.file("build").absolutePath)
}

// Проверяем результат упаковки, пока сборка ещё может остановить публикацию.
tasks.matching { it.name == "assembleRelease" }.configureEach {
    val apk = layout.buildDirectory.file("outputs/apk/release/app-release.apk")
    val inputsDir = layout.buildDirectory.dir("generated/project/assets")
    doLast {
        ZipFile(apk.get().asFile).use { zip ->
            for (file in listOf("lib/arm64-v8a/liburoboros_tinyasr.so", "assets/tinyasr/LICENSE.txt")) {
                check((zip.getEntry(file)?.size ?: 0L) > 0L) { "В APK отсутствует или пуст $file" }
            }
            for (name in listOf("project.graph.bin", "project.tokens.bin", "project.routes.bin")) {
                val entry = checkNotNull(zip.getEntry("assets/$name")) { "В APK нет $name" }
                val original = inputsDir.get().file(name).asFile.readBytes()
                check(original.isNotEmpty() && zip.getInputStream(entry).use { it.readBytes() }.contentEquals(original)) {
                    "Упаковка изменила ресурс $name"
                }
                println("Проверен ресурс APK $name, ${original.size} байт")
            }
        }
    }
}

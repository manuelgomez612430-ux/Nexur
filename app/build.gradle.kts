
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.ksp)
    alias(libs.plugins.androidx.room)
    alias(libs.plugins.google.services)
    alias(libs.plugins.firebase.crashlytics)
    alias(libs.plugins.firebase.perf)
}

room {
    // Esquemas exportados: permiten verificar migraciones y deben versionarse en git.
    schemaDirectory("$projectDir/schemas")
}

android {
    namespace = "com.gomezmart.app"
    compileSdk = 36
    ndkVersion = "30.0.16248370"

    dynamicFeatures += setOf(":feature_hotel", ":feature_loans", ":feature_products")


    defaultConfig {
        applicationId = "com.naxor.app"
        minSdk = 24
        targetSdk = 36
        versionCode = 97
        versionName = "1.5.84"

        // Idiomas incluidos en el APK (ver AppLanguage). Agregar aquí cada idioma nuevo.
        resourceConfigurations += listOf("es", "en", "pt", "it")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // AdMob (créditos IA por ver anuncios). IDs reales en gradle.properties: ADMOB_APP_ID y
        // ADMOB_REWARDED_AI_UNIT. Sin ellos se usan los IDs de prueba públicos de Google.
        manifestPlaceholders["admobAppId"] =
            project.findProperty("ADMOB_APP_ID")?.toString() ?: "ca-app-pub-3940256099942544~3347511713"

        ndk {
            debugSymbolLevel = "SYMBOL_TABLE"
        }
    }

    // Las credenciales de firma se leen de ~/.gradle/gradle.properties o de variables
    // de entorno ORG_GRADLE_PROJECT_MYAPP_RELEASE_*; nunca se guardan en el repositorio.
    val releaseStorePath = project.findProperty("MYAPP_RELEASE_STORE_FILE")?.toString()
    val releaseStorePassword = project.findProperty("MYAPP_RELEASE_STORE_PASSWORD")?.toString()
    val hasReleaseSigning = releaseStorePath != null && releaseStorePassword != null &&
        file(releaseStorePath).exists()

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseStorePath!!)
                storePassword = releaseStorePassword
                keyAlias = project.findProperty("MYAPP_RELEASE_KEY_ALIAS")?.toString()
                keyPassword = project.findProperty("MYAPP_RELEASE_KEY_PASSWORD")?.toString()
            }
        }
    }

    // El idioma se elige dentro de la app (AppLanguage), no por el del teléfono: Play no debe
    // separar los idiomas en descargas aparte, o un teléfono en español no tendría el inglés.
    bundle {
        language {
            enableSplit = false
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            
            ndk {
                abiFilters.addAll(listOf("armeabi-v7a", "arm64-v8a"))
                debugSymbolLevel = "SYMBOL_TABLE"
            }

            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            // Crashlytics: sube el mapping de R8 en cada release para ver stacktraces legibles.
            configure<com.google.firebase.crashlytics.buildtools.gradle.CrashlyticsExtension> {
                mappingFileUploadEnabled = true
            }
            val rewardedUnit = project.findProperty("ADMOB_REWARDED_AI_UNIT")?.toString()
                ?: "ca-app-pub-3940256099942544/5224354917"
            buildConfigField("String", "ADMOB_REWARDED_AI_UNIT", "\"$rewardedUnit\"")
            // Anuncio nativo del Mercado (espacio patrocinado). Sin la unidad real el espacio no se muestra.
            val marketplaceNativeUnit = project.findProperty("ADMOB_MARKETPLACE_NATIVE_UNIT")?.toString()
                ?: "ca-app-pub-3940256099942544/2247696110"
            buildConfigField("String", "ADMOB_MARKETPLACE_NATIVE_UNIT", "\"$marketplaceNativeUnit\"")
        }
        debug {
            // Debug SIEMPRE con la unidad de prueba: tocar anuncios reales propios hace que AdMob
            // suspenda la cuenta.
            buildConfigField("String", "ADMOB_REWARDED_AI_UNIT", "\"ca-app-pub-3940256099942544/5224354917\"")
            buildConfigField("String", "ADMOB_MARKETPLACE_NATIVE_UNIT", "\"ca-app-pub-3940256099942544/2247696110\"")
            // Por seguridad, debug usa la llave debug por defecto (no firma un APK debuggable=true
            // con el keystore de producción) salvo opt-in explícito local MYAPP_SIGN_DEBUG_WITH_RELEASE=true.
            isMinifyEnabled = false
            // En CI nunca se firma un APK debug con la llave de release.
            // En entorno local con credenciales configuradas en ~/.gradle/gradle.properties, se firma
            // con release por defecto para instalar encima del emulador sin perder datos/sesión
            // (se puede desactivar con -PMYAPP_SIGN_DEBUG_WITH_RELEASE=false).
            val isCi = System.getenv("CI")?.equals("true", ignoreCase = true) == true
            val signDebugWithRelease = project.findProperty("MYAPP_SIGN_DEBUG_WITH_RELEASE")
                ?.toString()?.equals("false", ignoreCase = true) != true
            if (hasReleaseSigning && !isCi && signDebugWithRelease) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin {
        jvmToolchain(17)
    }
    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    // La traducción al inglés (values-en) se completa por etapas: lo que falta se ve en español.
    lint {
        disable += "MissingTranslation"
    }

    // Empaquetado de recursos: se excluyen los metadatos de Maven duplicados.
    // (Los .mp4/.wav de demo de firebase-ai los gestiona AAPT2 y no se pueden
    //  excluir desde aquí; ocupan 206 KB y son inofensivos.)
    packaging {
        resources {
            excludes += setOf(
                "META-INF/*.kotlin_module",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/license*",
                "META-INF/NOTICE*",
                "META-INF/notice*",
                "META-INF/INDEX.LIST",
                "META-INF/*.version",
                "META-INF/AL2.0",
                "META-INF/LGPL2.1",
                "META-INF/versions/9/previous-compilation-data.bin"
            )
        }
    }

    applicationVariants.all {
        val variantName = name
        outputs.all {
            val output = this as com.android.build.gradle.internal.api.ApkVariantOutputImpl
            output.outputFileName = "GoMezMart_v${defaultConfig.versionName}_${variantName}.apk"
        }
    }
}

// Garantiza que todas las librerías nativas (.so) de terceros incluyan su archivo .so.sym
// dentro del App Bundle (BUNDLE-METADATA/com.android.tools.build.debugsymbols) para evitar
// la advertencia de símbolos nativos en Google Play Console.
tasks.matching { it.name == "extractReleaseNativeSymbolTables" }.configureEach {
    doLast {
        val mergedLibDir = layout.buildDirectory.dir("intermediates/merged_native_libs/release/mergeReleaseNativeLibs/out/lib").get().asFile
        val outSymDir = layout.buildDirectory.dir("intermediates/native_symbol_tables/release/extractReleaseNativeSymbolTables/out").get().asFile
        val sdkDir = android.sdkDirectory
        // Carpeta del NDK según el sistema donde se compila (Windows, macOS o Linux/CI).
        val osName = System.getProperty("os.name").lowercase()
        val (hostTag, exeSuffix) = when {
            osName.contains("windows") -> "windows-x86_64" to ".exe"
            osName.contains("mac") -> "darwin-x86_64" to ""
            else -> "linux-x86_64" to ""
        }
        val objcopy = File(sdkDir, "ndk/${android.ndkVersion}/toolchains/llvm/prebuilt/$hostTag/bin/llvm-objcopy$exeSuffix")
        if (mergedLibDir.exists()) {
            mergedLibDir.listFiles()?.filter { it.isDirectory }?.forEach { abiDir ->
                val targetAbiDir = File(outSymDir, abiDir.name)
                targetAbiDir.mkdirs()
                abiDir.listFiles()?.filter { it.extension == "so" }?.forEach { soFile ->
                    val symFile = File(targetAbiDir, "${soFile.name}.sym")
                    if (!symFile.exists()) {
                        if (objcopy.exists()) {
                            ProcessBuilder(
                                objcopy.absolutePath,
                                "--only-keep-debug",
                                soFile.absolutePath,
                                symFile.absolutePath
                            ).start().waitFor()
                        }
                        if (!symFile.exists()) {
                            soFile.copyTo(symFile, overwrite = true)
                        }
                    }
                }
            }
        }
    }
}

dependencies {
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    implementation(libs.androidx.swiperefreshlayout)
    
    // GMS Code Scanner y Google Sign-In (Credential Manager + fallback legacy)
    implementation(libs.google.scanner)
    // Lectura de la foto del DNI (registro de huéspedes) en el teléfono. Va en la base: ML Kit registra
    // sus componentes al abrir la app y fallaría si solo existiera en el módulo dinámico del hotel.
    // Versión de Google Play services: el modelo no va dentro del APK (la empaquetada sumaba ~10 MB).
    implementation("com.google.android.gms:play-services-mlkit-text-recognition:19.0.1")
    // Anuncios con recompensa para ganar créditos IA (solo se cargan al abrir la tienda de créditos).
    implementation("com.google.android.gms:play-services-ads:25.5.0")
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services.auth)
    implementation(libs.googleid)
    implementation(libs.google.auth)
    implementation(libs.google.location)
    
    // Mapa Gratuito (Sin necesidad de tarjeta)
    implementation(libs.osmdroid)
    
    // Imágenes (Optimización)
    implementation(libs.glide)

    // Gráficos
    implementation(libs.mpandroidchart)

    // Generador de códigos
    implementation(libs.zxing.core)

    // Room
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    
    // WorkManager
    implementation(libs.androidx.work.runtime.ktx)

    // Firebase
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.auth)
    implementation(libs.firebase.firestore)
    implementation(libs.firebase.storage)
    implementation(libs.firebase.analytics)
    implementation(libs.firebase.crashlytics)
    implementation(libs.firebase.messaging)
    implementation(libs.firebase.ai)
    implementation(libs.firebase.config)
    implementation(libs.firebase.perf)
    implementation(libs.firebase.appcheck.playintegrity)
    debugImplementation(libs.firebase.appcheck.debug)

    // Network (Consultas RUC/DNI)
    implementation(libs.retrofit)
    implementation(libs.retrofit.gson)

    // Supabase (Almacenamiento de Imágenes)
    implementation(platform(libs.supabase.bom))
    implementation(libs.supabase.storage)
    implementation(libs.ktor.client.android)
    implementation(libs.ktor.client.core)

    // Recorte de Imágenes (Moderno)
    implementation(libs.image.cropper)

    // Play Feature Delivery y Updates (Descarga de Módulos y Actualización desde Play Store)
    implementation(libs.play.feature.delivery)
    implementation(libs.play.app.update)

    // Google Play Billing (Suscripciones y Productos In-App)
    implementation(libs.play.billing)

    // Forzar j2objc-annotations como implementation para compatibilidad con AGP Dynamic Features
    implementation(libs.j2objc.annotations)

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.room.testing)
}

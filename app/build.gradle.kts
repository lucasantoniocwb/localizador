// Copyright (C) 2026 Lucas Antonio Ferreira de Oliveira
// SPDX-License-Identifier: GPL-3.0-or-later
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// A assinatura é opcional: só é usada se existir o arquivo chaves/chave.properties,
// com as linhas arquivo=, apelido= e senha=. Sem ele, o instalador sai sem assinatura.
val chave = Properties().apply {
    val f = rootProject.file("chaves/chave.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "app.localizador"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.lucasantoniocwb.localizador"
        minSdk = 33
        targetSdk = 35
        versionCode = 5
        versionName = "2.3"
    }

    signingConfigs {
        create("distribuicao") {
            if (chave.isNotEmpty()) {
                storeFile = rootProject.file("chaves/" + chave.getProperty("arquivo"))
                storePassword = chave.getProperty("senha")
                keyAlias = chave.getProperty("apelido")
                keyPassword = chave.getProperty("senha")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (chave.isNotEmpty()) signingConfig = signingConfigs.getByName("distribuicao")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

// Nenhuma dependencia externa: o aplicativo usa apenas APIs da plataforma Android.
// O leitor do formato protocol buffers do arquivo .osm.pbf esta em Protobuf.kt.
dependencies { }

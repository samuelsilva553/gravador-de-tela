plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.gravador.tela"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.gravador.tela"
        minSdk = 29
        targetSdk = 34
        versionCode = 3
        versionName = "3.0"
    }

    // Chave fixa dentro do repositório: todo build sai assinado igual,
    // então a v3, v4... instalam por cima da anterior sem desinstalar.
    signingConfigs {
        create("fixa") {
            storeFile = file("gravador.p12")
            storeType = "pkcs12"
            storePassword = "gravador"
            keyAlias = "gravador"
            keyPassword = "gravador"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("fixa")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.buno.freespace"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.buno.freespace"
        // Android 4.1 (Jelly Bean) ate o mais recente
        minSdk = 16
        targetSdk = 34
        // O GitHub Actions passa o numero do build: 1.0.1, 1.0.2, 1.0.3...
        val build = (project.findProperty("buildNumber") as String?)?.toIntOrNull() ?: 1
        versionCode = build
        versionName = "1.0.$build"
    }

    // Chave fixa (vem do segredo KEYSTORE_BASE64 do GitHub) para que cada
    // versao nova instale por cima da anterior sem desinstalar.
    val releaseKeystore = file("release.keystore")
    val keystorePassword = System.getenv("KEYSTORE_PASSWORD")
    signingConfigs {
        create("release") {
            if (releaseKeystore.exists() && keystorePassword != null) {
                storeFile = releaseKeystore
                storePassword = keystorePassword
                keyAlias = "freespace"
                keyPassword = keystorePassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (releaseKeystore.exists() && keystorePassword != null)
                signingConfigs.getByName("release")
            else
                signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
    kotlinOptions {
        jvmTarget = "1.8"
    }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    // Sem AndroidX de proposito: so API nativa = funciona do Android 4.1 ao 16
    implementation("org.jetbrains.kotlin:kotlin-stdlib:1.9.24")
}

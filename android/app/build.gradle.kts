plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Signature fixe (sinon chaque APK compilé par GitHub a une clé différente
// et Android refuse la mise à jour) : fournie par les secrets GitHub, si présents.
val fichierCle = System.getenv("MT_KEYSTORE_FILE")

android {
    namespace = "fr.matheo.mangatranslator"
    compileSdk = 35

    defaultConfig {
        applicationId = "fr.matheo.mangatranslator"
        minSdk = 26
        targetSdk = 35
        // Numéro du build GitHub : chaque APK est plus récent que le précédent
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "0.1.${versionCode}"
    }

    signingConfigs {
        if (fichierCle != null) {
            create("perso") {
                storeFile = file(fichierCle)
                storePassword = System.getenv("MT_KEYSTORE_PASSWORD")
                keyAlias = "mangatranslator"
                keyPassword = System.getenv("MT_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("perso") ?: signingConfigs.getByName("debug")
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

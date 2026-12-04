plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("app.cash.paparazzi")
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
        // Bibliothèques natives de ML Kit : seulement pour les téléphones 64 bits récents
        // (les versions x86 / 32 bits triplaient la taille de l'APK)
        ndk { abiFilters += "arm64-v8a" }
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

    // Le code de l'extension (commun.js, content.js, content.css) est repris tel quel
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/extension"))
}

val copierExtension by tasks.registering(Copy::class) {
    from("../../extension") { include("commun.js", "content.js", "content.css") }
    into(layout.buildDirectory.dir("generated/extension/extension"))
}
tasks.named("preBuild") { dependsOn(copierExtension) }

dependencies {
    // addWebMessageListener / addDocumentStartJavaScript
    implementation("androidx.webkit:webkit:1.12.1")
    // Composants modernes (Material 3) : boutons, interrupteurs, feuilles du bas…
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    testImplementation("junit:junit:4.13.2")
    // Traduction anglais → français sur le téléphone (remplace l'API Translator de Chrome)
    implementation("com.google.mlkit:translate:17.0.3")
}

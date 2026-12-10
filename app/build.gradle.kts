plugins {
    id("com.android.application")
}

android {
    namespace = "org.ham.qmxpan"
    compileSdk = 37

    defaultConfig {
        applicationId = "org.ham.qmxpan"
        minSdk = 33
        targetSdk = 36
        versionCode = 4
        versionName = "0.4"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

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
        versionCode = 1
        versionName = "0.1-hwtest"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

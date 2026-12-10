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
        versionCode = 5
        versionName = "0.5"
        ndk {
            abiFilters += "arm64-v8a"   // Galaxy Tab S9
        }
    }

    // FT8/FT4 decoder (ft8_lib, C)
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

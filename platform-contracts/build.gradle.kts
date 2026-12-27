plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.jiushuin.miniwindow.contracts"
    compileSdk = 36
    defaultConfig.minSdk = 33
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    // Not applied (AGP 9 compiles Kotlin itself): only puts a newer Kotlin compiler on the build classpath.
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

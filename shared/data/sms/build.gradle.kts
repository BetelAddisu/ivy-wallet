plugins {
    id("ivy.feature")
}

android {
    namespace = "com.ivy.sms"
}

dependencies {
    implementation(projects.shared.base)
    implementation(projects.shared.data.core)
    api(projects.shared.data.model)
    implementation(projects.shared.domain)
    implementation(projects.temp.legacyCode)

    implementation(libs.androidx.work)
    implementation(libs.timber)
    implementation(libs.datastore)

    testImplementation(projects.shared.data.modelTesting)
    testImplementation(libs.bundles.testing)
}

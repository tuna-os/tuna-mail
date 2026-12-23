plugins {
    id(ThunderbirdPlugins.Library.jvm)
    alias(libs.plugins.android.lint)
}

dependencies {
    api(projects.backend.api)
    api(projects.core.common)
    api(libs.tb.mobile.components.core.outcome)

    implementation(projects.feature.mail.folder.api)

    testImplementation(projects.backend.testing)
}

plugins {
    id(ThunderbirdPlugins.Library.jvm)
    alias(libs.plugins.android.lint)
}

dependencies {
    api(projects.backend.api)
    api(libs.tb.mobile.components.core.outcome)

    implementation(projects.core.common)
    implementation(projects.feature.mail.folder.api)

    testImplementation(projects.backend.testing)
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}

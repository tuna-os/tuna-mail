// Downloads flexmark, Spotless' Markdown formatter, and its dependencies from Google's mirror of Maven Central.
// Used by the "Static checks" job. Maven Central rate-limits the shared runners (HTTP 429), and the Gradle cache can't
// help: Spotless resolves its tools in detached configurations, which ci-resolve-dependencies.init.gradle.kts misses.
beforeSettings {
    // Runs before the settings script, so the mirror is asked first. All other groups still come from Maven Central.
    dependencyResolutionManagement.repositories {
        maven(url = "https://maven-central.storage-download.googleapis.com/maven2/") {
            name = "MavenCentralMirror"
            mavenContent {
                releasesOnly()
                includeGroup("com.ibm.icu")
                includeGroup("com.openhtmltopdf")
                includeGroup("com.vladsch.flexmark")
                includeGroup("commons-logging")
                includeGroup("de.rototor.pdfbox")
                includeGroup("org.apache.pdfbox")
                includeGroup("org.jsoup")
                includeGroup("org.nibor.autolink")
                includeModule("org.apache", "apache")
                includeModule("org.apache.commons", "commons-parent")
                includeModule("org.jetbrains", "annotations")
            }
        }
    }
}

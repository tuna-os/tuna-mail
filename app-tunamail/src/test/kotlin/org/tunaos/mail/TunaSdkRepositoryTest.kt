package org.tunaos.mail

import assertk.assertThat
import assertk.assertions.isEmpty
import assertk.assertions.isNotEmpty
import java.io.File
import kotlin.test.Test

/**
 * The prebuilt Tuta and Proton SDKs are checked against a pinned SHA-256 when fetched into `third_party/maven`.
 * Every SDK group a module uses must be served by that directory only.
 */
class TunaSdkRepositoryTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, SETTINGS).isFile }
    private val settings = File(root, SETTINGS).readText()

    @Test
    fun `every SDK a Tuna Mail module depends on comes from the pinned repository only`() {
        // Arrange
        val exclusiveGroups = INCLUDED_GROUP.findAll(exclusiveContentBlock()).map { it.groupValues[1] }.toSet()

        // Act
        val sdkGroups = tunaMailBuildFiles().flatMap { SDK_DEPENDENCY.findAll(it.readText()) }
            .map { it.groupValues[1] }
            .toSet()

        // Assert
        assertThat(sdkGroups).isNotEmpty()
        assertThat(sdkGroups - exclusiveGroups).isEmpty()
    }

    /** The body of the `exclusiveContent { ... }` block of the settings script; empty when it has none. */
    private fun exclusiveContentBlock(): String {
        var depth = 1
        return settings.substringAfter(EXCLUSIVE_CONTENT, missingDelimiterValue = "").takeWhile { char ->
            when (char) {
                '{' -> depth++
                '}' -> depth--
            }
            depth > 0
        }
    }

    /** The build file of each module the settings script includes, `:backend:tuta` as `backend/tuta`. */
    private fun tunaMailBuildFiles(): List<File> {
        val included = settings.substringAfter("include(").substringBefore(")")
        return MODULE.findAll(included)
            .map { File(root, it.groupValues[1].replace(':', '/') + "/build.gradle.kts") }
            .toList()
    }

    private companion object {
        const val SETTINGS = "tools/tunamail/tunamail.settings.gradle.kts"
        const val EXCLUSIVE_CONTENT = "exclusiveContent {"
        val INCLUDED_GROUP = Regex("""includeGroup\("([^"]+)"\)""")
        val MODULE = Regex("""":([A-Za-z0-9:-]+)"""")
        val SDK_DEPENDENCY = Regex(""""(org\.tunaos\.[a-z.]+):[A-Za-z0-9-]+:[^"]+"""")
    }
}

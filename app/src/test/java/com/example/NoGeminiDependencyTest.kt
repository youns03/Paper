package com.example

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NoGeminiDependencyTest {

    @Test
    fun mainSourceTreeContainsNoGeminiOrCloudLlmReferences() {
        val forbidden = listOf(
            "gemini",
            "generativelanguage",
            "geminidocumentairepository",
            "gemininetworkpolicy",
            "gemininetworkmonitor",
            "geminiapiclient",
            "gemini_api_key",
            "google_generative_ai",
            "ocrprovidermode",
            "firebase.ai",
            "com.google.ai.client.generativeai"
        )

        val candidates = listOf(
            File("src/main/java"),
            File("app/src/main/java")
        )
        val sourceRoot = candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate app/src/main/java from ${File(".").absolutePath}")

        val violations = mutableListOf<String>()
        sourceRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                val content = file.readText().lowercase()
                forbidden.forEach { token ->
                    if (content.contains(token)) {
                        violations.add("${file.path} contains forbidden token '$token'")
                    }
                }
            }

        assertTrue(
            "Found forbidden Gemini/cloud-AI references:\n${violations.joinToString("\n")}",
            violations.isEmpty()
        )
    }
}

// FILE: app/src/test/java/com/noslop/app/data/BurnableIdentityFlowArchitectureTest.kt
package com.noslop.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOSLOP_BURNABLE_FLOW_V1: a new secondary (creator) identity reaches the ViewModel's burnableKeys at once,
 * so a chat with a creator followed in this session decrypts (checked in the source).
 */
class BurnableIdentityFlowArchitectureTest {

    private val javaRoot: File by lazy {
        val root = File(".").canonicalFile
        val dir = File(root, "src/main/java").let { if (it.exists()) it else File(root, "app/src/main/java") }
        assertTrue("Could not locate src/main/java", dir.exists())
        dir
    }

    private fun source(path: String) = File(javaRoot, "com/noslop/app/$path").readText()

    @Test
    fun aNewSecondaryIdentityIsAnnounced() {
        val repo = source("data/NoSlopRepository.kt")
        assertTrue(
            "generateBurnableIdentity must emit identityUpdateFlow",
            repo.contains("identityRepository.generateBurnableIdentity().also { _identityUpdateFlow.emit(Unit) }")
        )
    }

    @Test
    fun clearingAndRestoringAreAnnouncedToo() {
        val repo = source("data/NoSlopRepository.kt")
        val clear = repo.substringAfter("suspend fun clearBurnableIdentity() {").substringBefore("\n    }\n")
        assertTrue("clearBurnableIdentity must emit identityUpdateFlow", clear.contains("_identityUpdateFlow.emit(Unit)"))
        assertTrue(repo.contains("identityRepository.restoreBurnableIdentity(bObj).also {"))
        assertTrue(repo.contains("if (it is IdentityRestoreResult.Success) _identityUpdateFlow.emit(Unit)"))
    }

    @Test
    fun onlyTheRepositoryWrapperMakesOne() {
        // Anything that called IdentityRepository directly would skip the announcement.
        val direct = javaRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { it.readText().contains("identityRepository.generateBurnableIdentity(") }
            .map { it.name }
            .toList()
        assertEquals(listOf("NoSlopRepository.kt"), direct)
        val repo = source("data/NoSlopRepository.kt")
        assertEquals(1, Regex("""identityRepository\.generateBurnableIdentity\(""").findAll(repo).count())
    }
}

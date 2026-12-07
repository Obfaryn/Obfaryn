package com.peco2282.obfaryn.core.assembly

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

class OutputTransactionTest {
  private fun text(path: Path) = String(Files.readAllBytes(path))
  private fun write(path: Path, value: String) { Files.write(path, value.toByteArray()) }

  private fun leftovers(vararg dirs: Path): List<String> = dirs.flatMap { dir ->
    Files.list(dir).use { stream ->
      stream.map { it.fileName.toString() }.filter { it.startsWith(".obfaryn-") }
        .collect(java.util.stream.Collectors.toList<String>())
    }
  }

  @Test fun commitPublishesNewAndReplacesExistingFilesAndLeavesNoTemporaryFiles(@TempDir dir: Path) {
    val existing = dir.resolve("a.jar").also { write(it, "old") }
    val created = dir.resolve("sub/b.jar")
    val transaction = OutputTransaction()
    write(transaction.stage(existing), "new a")
    write(transaction.stage(created), "new b")
    // Nothing is visible before commit.
    assertEquals("old", text(existing))
    assertFalse(Files.exists(created))
    transaction.commit()
    transaction.finish()
    assertEquals("new a", text(existing))
    assertEquals("new b", text(created))
    assertEquals(emptyList<String>(), leftovers(dir, dir.resolve("sub")))
  }

  @Test fun stagingTheSameDestinationTwiceReusesOneFile(@TempDir dir: Path) {
    val transaction = OutputTransaction()
    val out = dir.resolve("a.jar")
    assertEquals(transaction.stage(out), transaction.stage(out))
    transaction.rollback()
    assertEquals(emptyList<String>(), leftovers(dir))
  }

  @Test fun rollbackAfterCommitRestoresPreviousFilesAndRemovesNewOnes(@TempDir dir: Path) {
    val existing = dir.resolve("a.jar").also { write(it, "old") }
    val created = dir.resolve("b.jar")
    val transaction = OutputTransaction()
    write(transaction.stage(existing), "new a")
    write(transaction.stage(created), "new b")
    transaction.commit()
    transaction.rollback()
    assertEquals("old", text(existing))
    assertFalse(Files.exists(created))
    assertEquals(emptyList<String>(), leftovers(dir))
  }

  @Test fun stagingAfterAnEarlierCommitPublishesOnlyTheNewEntries(@TempDir dir: Path) {
    val first = dir.resolve("a.jar")
    val transaction = OutputTransaction()
    write(transaction.stage(first), "a")
    transaction.commit()
    write(first, "changed after commit") // e.g. an afterWrite processor rewriting the JAR
    val second = dir.resolve("mapping.txt")
    write(transaction.stage(second), "m")
    transaction.commit()
    assertEquals("changed after commit", text(first)) { "an already published file is not published again" }
    assertEquals("m", text(second))
    transaction.finish()
    assertEquals(emptyList<String>(), leftovers(dir))
  }

  @Test fun failureWhilePublishingRestoresWhatWasAlreadyPublished(@TempDir dir: Path) {
    assumeTrue(Files.getFileStore(dir).supportsFileAttributeView("posix")) { "needs POSIX permissions" }
    val locked = dir.resolve("locked").also { Files.createDirectory(it) }
    val first = dir.resolve("a.jar").also { write(it, "old a") }
    val second = locked.resolve("b.jar")
    val transaction = OutputTransaction()
    write(transaction.stage(first), "new a")
    write(transaction.stage(second), "new b")
    // A read-only directory refuses the final move of the second file (the first is already published).
    Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("r-xr-xr-x"))
    try {
      assumeTrue(!Files.isWritable(locked)) { "permissions are not enforced (running as root?)" }
      val failure = assertThrows(java.io.IOException::class.java) { transaction.commit() }
      assertEquals("old a", text(first)) { "the first published file is rolled back" }
      assertFalse(Files.exists(second))
      assertEquals(emptyList<String>(), leftovers(dir)) { "nothing is left behind where cleanup was possible" }
      // The staging file in the read-only directory cannot be deleted; that is reported, not hidden.
      assertTrue(failure.suppressed.isNotEmpty()) { "an undeletable staging file is recorded on the failure" }
    } finally {
      Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("rwxr-xr-x"))
    }
  }
}

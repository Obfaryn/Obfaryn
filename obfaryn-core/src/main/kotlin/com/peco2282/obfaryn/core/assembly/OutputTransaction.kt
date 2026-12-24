package com.peco2282.obfaryn.core.assembly

import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission

/**
 * Stage-then-publish output for several files (JARs, mapping, reports) that must succeed or fail together.
 *
 * Each file is first written to a staging file beside its destination (same directory, so the
 * final move stays on one filesystem). Only after every artifact is staged does [commit] replace the
 * destinations, moving any existing file aside first. [rollback] restores the previous files and
 * removes what was published; [finish] discards the backups.
 *
 * This is best-effort crash-free-process atomicity, not a filesystem transaction: each individual
 * replacement is atomic where the filesystem supports it, but the set is not, and a killed process
 * can leave staging or backup files (`.obfaryn-*`) behind. It takes no locks.
 */
class OutputTransaction {
  private class Entry(val destination: Path, val staged: Path) {
    var backup: Path? = null
    var published = false
  }

  private val entries = LinkedHashMap<Path, Entry>()

  /** Creates (and remembers) the staging file for [destination]; the caller writes the archive there. */
  fun stage(destination: Path): Path {
    return entries.getOrPut(destination) {
      val parent = destination.toAbsolutePath().parent
      Files.createDirectories(parent)
      val staged = Files.createTempFile(parent, ".obfaryn-", ".staging")
      // createTempFile forces owner-only perms (0600); the published artifact is then moved from it
      // and would inherit 0600 instead of the umask default the direct JarWriter path produces.
      // Restore the directory's umask-default perms (POSIX only; best-effort, skipped elsewhere).
      umaskDefaultPermissions(parent)?.let { perms ->
        runCatching { Files.setPosixFilePermissions(staged, perms) }
      }
      Entry(destination, staged)
    }.staged
  }

  /** The permissions a plainly created file gets in [parent] (i.e. 0666 masked by umask), or null off POSIX. */
  private fun umaskDefaultPermissions(parent: Path): Set<PosixFilePermission>? = runCatching {
    val probe = parent.resolve(".obfaryn-perm-${java.util.UUID.randomUUID()}.probe")
    try {
      Files.createFile(probe)
      Files.getPosixFilePermissions(probe)
    } finally {
      Files.deleteIfExists(probe)
    }
  }.getOrNull()

  /**
   * Publishes every staged file not yet published; may be called again after staging more. On
   * failure everything published so far, by any call, is rolled back first.
   */
  fun commit() {
    try {
      for (entry in entries.values.filter { !it.published }) {
        if (Files.exists(entry.destination, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
          val backup = Files.createTempFile(entry.destination.toAbsolutePath().parent, ".obfaryn-", ".backup")
          Files.move(entry.destination, backup, StandardCopyOption.REPLACE_EXISTING)
          entry.backup = backup
        }
        move(entry.staged, entry.destination)
        entry.published = true
      }
    } catch (failure: Throwable) {
      rollback(failure)
      throw failure
    }
  }

  /** Restores previous destinations and deletes anything this transaction created. Never throws. */
  fun rollback(cause: Throwable? = null) {
    for (entry in entries.values.reversed()) {
      runCatching {
        if (entry.published) Files.deleteIfExists(entry.destination)
        entry.backup?.let { move(it, entry.destination) }
      }.onFailure { cause?.addSuppressed(it) }
      runCatching { Files.deleteIfExists(entry.staged) }.onFailure { cause?.addSuppressed(it) }
    }
    entries.clear()
  }

  /** Discards backups after a fully successful run. */
  fun finish() {
    for (entry in entries.values) {
      runCatching { entry.backup?.let(Files::deleteIfExists) }
      runCatching { Files.deleteIfExists(entry.staged) }
    }
    entries.clear()
  }

  private fun move(from: Path, to: Path) {
    try {
      Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } catch (_: AtomicMoveNotSupportedException) {
      Files.move(from, to, StandardCopyOption.REPLACE_EXISTING)
    }
  }
}

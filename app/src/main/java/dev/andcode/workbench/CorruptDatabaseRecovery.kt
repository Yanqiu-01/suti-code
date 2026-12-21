package dev.andcode.workbench

import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal class CorruptDatabaseOpenHelperFactory(
  private val delegate: SupportSQLiteOpenHelper.Factory = FrameworkSQLiteOpenHelperFactory(),
  private val onCorrupt: (Exception) -> Unit = {},
) : SupportSQLiteOpenHelper.Factory {
  override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper {
    val upstream = configuration.callback
    val wrapped = SupportSQLiteOpenHelper.Configuration.builder(configuration.context)
      .name(configuration.name)
      .noBackupDirectory(configuration.useNoBackupDirectory)
      .allowDataLossOnRecovery(configuration.allowDataLossOnRecovery)
      .callback(object : SupportSQLiteOpenHelper.Callback(upstream.version) {
        override fun onConfigure(db: SupportSQLiteDatabase) = upstream.onConfigure(db)
        override fun onCreate(db: SupportSQLiteDatabase) = upstream.onCreate(db)
        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
          upstream.onUpgrade(db, oldVersion, newVersion)
        override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
          upstream.onDowngrade(db, oldVersion, newVersion)
        override fun onOpen(db: SupportSQLiteDatabase) = upstream.onOpen(db)
        override fun onCorruption(db: SupportSQLiteDatabase) {
          val dbPath = db.path?.takeIf { it.isNotBlank() && it != ":memory:" }
            ?: configuration.name?.let { configuration.context.getDatabasePath(it).path }
          val backedUp = dbPath?.let { runCatching { backupCorruptDatabaseFiles(File(it)) }.getOrNull() }
          onCorrupt(IllegalStateException("SQLite database corrupted" + (backedUp?.let { "; backup=${it.name}" } ?: "")))
          upstream.onCorruption(db)
        }
      })
      .build()
    return delegate.create(wrapped)
  }
}

/** Snapshot a corrupted SQLite file (plus WAL/SHM) before Room wipes and recreates it. */
internal fun backupCorruptDatabaseFiles(
  dbFile: File,
  timestamp: Long = System.currentTimeMillis(),
  maxBackups: Int = 2,
): File? {
  val dir = dbFile.parentFile ?: return null
  if (!dbFile.isFile) return null
  val prefix = "${dbFile.name}.corrupt."
  val backupBase = File(dir, "$prefix$timestamp")
  for (suffix in listOf("", "-wal", "-shm")) {
    val src = File(dir, dbFile.name + suffix)
    if (src.isFile) {
      Files.copy(src.toPath(), File(dir, backupBase.name + suffix).toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
  }
  val backups = dir.listFiles()
    ?.filter { it.isFile && it.name.startsWith(prefix) && !it.name.endsWith("-wal") && !it.name.endsWith("-shm") }
    ?.sortedByDescending { it.name }
    .orEmpty()
  for (stale in backups.drop(maxBackups.coerceAtLeast(1))) {
    for (suffix in listOf("", "-wal", "-shm")) {
      File(dir, stale.name + suffix).delete()
    }
  }
  return backupBase
}

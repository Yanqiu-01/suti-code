package dev.andcode.workbench

import android.content.SharedPreferences
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class Iteration99StabilityTest {
  @Test fun safeUiPreferencesFallsBackOnTypeMismatchAndNonFiniteFloat() {
    val raw = object : SharedPreferences {
      private val values = mapOf<String, Any>(
        "theme" to "not-an-int",
        "font.scale" to Float.NaN,
        "manual.approval" to 123,
        "ok.int" to 7,
        "ok.float" to 1.25f,
      )
      override fun getAll(): MutableMap<String, *> = values.toMutableMap()
      override fun getString(key: String?, defValue: String?): String? = values[key] as? String ?: defValue
      override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
      override fun getInt(key: String?, defValue: Int): Int =
        if (values.containsKey(key)) values[key] as Int else defValue
      override fun getLong(key: String?, defValue: Long): Long =
        if (values.containsKey(key)) values[key] as Long else defValue
      override fun getFloat(key: String?, defValue: Float): Float =
        if (values.containsKey(key)) values[key] as Float else defValue
      override fun getBoolean(key: String?, defValue: Boolean): Boolean =
        if (values.containsKey(key)) values[key] as Boolean else defValue
      override fun contains(key: String?): Boolean = values.containsKey(key)
      override fun edit(): SharedPreferences.Editor = throw UnsupportedOperationException()
      override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
      override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }
    val safe = SafeUiPreferences(raw)
    assertEquals(0, safe.getInt("theme", 0))
    assertEquals(1f, safe.getFloat("font.scale", 1f), 0.0001f)
    assertFalse(safe.getBoolean("manual.approval", false))
    assertEquals(7, safe.getInt("ok.int", 0))
    assertEquals(1.25f, safe.getFloat("ok.float", 1f), 0.0001f)
  }

  @Test fun corruptDatabaseBackupSnapshotsWalAndPrunesOldCopies() {
    val dir = Files.createTempDirectory("andcode-db-backup-").toFile()
    try {
      val db = File(dir, "workbench.db").apply { writeText("main-db") }
      File(dir, "workbench.db-wal").writeText("wal-data")
      File(dir, "workbench.db-shm").writeText("shm-data")

      val first = backupCorruptDatabaseFiles(db, timestamp = 1000L, maxBackups = 2)
      val second = backupCorruptDatabaseFiles(db, timestamp = 2000L, maxBackups = 2)
      val third = backupCorruptDatabaseFiles(db, timestamp = 3000L, maxBackups = 2)

      assertNotNull(first)
      assertNotNull(second)
      assertNotNull(third)
      assertFalse(first!!.exists())
      assertFalse(File(dir, "${first.name}-wal").exists())
      assertTrue(second!!.isFile)
      assertEquals("wal-data", File(dir, "${second.name}-wal").readText())
      assertTrue(third!!.isFile)
      assertEquals("main-db", third.readText())
      assertEquals("shm-data", File(dir, "${third.name}-shm").readText())
    } finally {
      dir.deleteRecursively()
    }
  }
}

package dev.andcode.workbench

import android.content.SharedPreferences

/** Older UI settings can have the wrong primitive type. A single bad value must not block startup. */
internal class SafeUiPreferences(private val source: SharedPreferences) : SharedPreferences by source {
  private inline fun <T> read(fallback: T, get: () -> T): T =
    try { get() } catch (_: ClassCastException) { fallback }

  override fun getBoolean(key: String?, defValue: Boolean) = read(defValue) { source.getBoolean(key, defValue) }
  override fun getInt(key: String?, defValue: Int) = read(defValue) { source.getInt(key, defValue) }
  override fun getLong(key: String?, defValue: Long) = read(defValue) { source.getLong(key, defValue) }
  override fun getFloat(key: String?, defValue: Float) = read(defValue) {
    source.getFloat(key, defValue).takeIf { it.isFinite() } ?: defValue
  }
  override fun getString(key: String?, defValue: String?) = read(defValue) { source.getString(key, defValue) }
  override fun getStringSet(key: String?, defValues: MutableSet<String>?) =
    read(defValues) { source.getStringSet(key, defValues) }
}

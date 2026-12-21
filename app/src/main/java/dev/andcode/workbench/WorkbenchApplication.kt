package dev.andcode.workbench

import android.app.Application
import androidx.room.Room
import dev.andcode.workbench.data.WorkbenchDatabase
import dev.andcode.workbench.data.WorkbenchMigrations

open class WorkbenchApplication:Application() {
 lateinit var database:WorkbenchDatabase; private set
 internal val runtime by lazy { TaskRuntime(this) }
 internal val runnerSettings by lazy { RunnerSettings(this) }
 internal val localEnvironment by lazy { LocalEnvironmentManager(this) }
  internal val diagnostics by lazy {AppDiagnostics(this)}
  internal val completionOverlay by lazy { TaskCompletionOverlay(this) }
 internal val engine by lazy { createEngine() }
 protected open fun createEngine()=WorkbenchModel(this)
 protected open fun createDatabase()=Room.databaseBuilder(this,WorkbenchDatabase::class.java,"workbench.db").openHelperFactory(CorruptDatabaseOpenHelperFactory { diagnostics.recordFailure("database-corruption", it) }).addMigrations(WorkbenchMigrations.FROM_1_TO_2,WorkbenchMigrations.FROM_2_TO_3,WorkbenchMigrations.FROM_3_TO_4,WorkbenchMigrations.FROM_4_TO_5,WorkbenchMigrations.FROM_5_TO_6,WorkbenchMigrations.FROM_6_TO_7).setJournalMode(androidx.room.RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING).build()
 override fun onCreate(){super.onCreate();diagnostics.install();installPdfReader(this);database=createDatabase()}
}

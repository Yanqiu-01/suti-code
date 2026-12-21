package dev.andcode.workbench.data

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

object WorkbenchMigrations {
 val FROM_6_TO_7=object:Migration(6,7) {
  override fun migrate(db:SupportSQLiteDatabase) {
   db.execSQL("ALTER TABLE `events` ADD COLUMN `detailVersion` INTEGER NOT NULL DEFAULT 0")
  }
 }
 val FROM_5_TO_6=object:Migration(5,6) {
  override fun migrate(db:SupportSQLiteDatabase) {
   db.execSQL("ALTER TABLE `events` ADD COLUMN `outputTokens` INTEGER")
   db.execSQL("ALTER TABLE `events` ADD COLUMN `outputEstimated` INTEGER")
  }
 }
 val FROM_4_TO_5=object:Migration(4,5) {
  override fun migrate(db:SupportSQLiteDatabase) {
   db.execSQL("ALTER TABLE `profiles` ADD COLUMN `modelsJson` TEXT NOT NULL DEFAULT '[]'")
   db.execSQL("ALTER TABLE `profiles` ADD COLUMN `reasoningEffort` TEXT NOT NULL DEFAULT ''")
   db.execSQL("ALTER TABLE `projects` ADD COLUMN `selectedModel` TEXT NOT NULL DEFAULT ''")
   db.execSQL("ALTER TABLE `tasks` ADD COLUMN `reasoningEffort` TEXT NOT NULL DEFAULT ''")
  }
 }

 val FROM_1_TO_2=object:Migration(1,2) {
  override fun migrate(db:SupportSQLiteDatabase) {
   db.execSQL("CREATE TABLE IF NOT EXISTS `context_snapshots` (`id` TEXT NOT NULL, `taskId` TEXT NOT NULL, `history` TEXT NOT NULL, `summary` TEXT NOT NULL, `automatic` INTEGER NOT NULL, `created` INTEGER NOT NULL, PRIMARY KEY(`id`))")
  }
 }
 val FROM_2_TO_3=object:Migration(2,3) {
  override fun migrate(db:SupportSQLiteDatabase) {
   db.execSQL("ALTER TABLE `profiles` ADD COLUMN `windowTokens` INTEGER")
   db.execSQL("ALTER TABLE `tasks` ADD COLUMN `windowTokens` INTEGER")
  }
 }
 val FROM_3_TO_4=object:Migration(3,4) {
  override fun migrate(db:SupportSQLiteDatabase) {
   db.execSQL("CREATE TABLE IF NOT EXISTS `composer_drafts` (`projectId` TEXT NOT NULL, `threadId` TEXT NOT NULL, `body` TEXT NOT NULL, `refs` TEXT NOT NULL, PRIMARY KEY(`projectId`, `threadId`))")
  }
 }
}

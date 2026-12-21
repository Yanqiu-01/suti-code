package dev.andcode.workbench.data;

import androidx.room.Database;
import androidx.room.RoomDatabase;

@Database(entities={Rows.Project.class,Rows.Profile.class,Rows.Task.class,Rows.Event.class,Rows.Patch.class,Rows.ContextSnapshot.class,Rows.ComposerDraft.class},version=7,exportSchema=false)
public abstract class WorkbenchDatabase extends RoomDatabase { public abstract Store store(); }

package dev.andcode.workbench

import dev.andcode.workbench.data.Rows
import org.junit.Assert.assertEquals
import org.junit.Test

class WorkspaceStateTest {
  @Test
  fun leavingClearsProjectDataWithoutDroppingPreferencesOrRunningTask() {
    val global = WorkbenchUi(
      theme = 2,
      palette = 3,
      backgroundRevision = 7,
      fontScale = 1.3f,
      runningId = "still-running",
      customSystem = "global instruction",
      manualApproval = true,
    )
    val active = global.copy(
      project = Rows.Project(),
      task = Rows.Task(),
      tasks = listOf(Rows.Task()),
      events = listOf(Rows.Event()),
      patches = listOf(Rows.Patch()),
      files = listOf("old.csv"),
      references = listOf("old.csv"),
      editorPath = "old.csv",
      editorText = "data",
      editorPaged = true,
      editorPageLine = 100,
      editorNextLine = 160,
      editorNextColumn = 9,
      editorHasMore = true,
      editorFullAvailable = true,
      workspaceSummary = "old project",
      workspaceDiagnostics = "old metadata",
      workspacePartial = true,
      baseSystem = "old system prompt",
      planMode = true,
      targetGoal = "old goal",
      draft = "old draft",
      profileId = "old profile",
      modelId = "old model",
      historyTokens = 100,
      usageTokens = 1200,
      contextTokensExact = true,
      contextOverhead = 123,
      query = "old text",
      reviewPatchId = "old patch",
      tab = 1,
    )
    assertEquals(global.recountContext(), active.leaveWorkspace())
  }
}

package dev.andcode.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class EditScopeTest {
  @Rule @JvmField val temp = TemporaryFolder()

  @Test
  fun directoryAndFileAllowlistControlWritesStrictly() {
    val allowedDir = temp.newFolder("allowed_dir")
    val otherDir = temp.newFolder("other_dir")
    val allowedFile = File(otherDir, "editable.txt").apply { writeText("old") }
    val blockedFile = File(otherDir, "readonly.txt").apply { writeText("keep") }
    val insideAllowed = File(allowedDir, "sub/new.kt")

    val scope = EditScope(directories = listOf(allowedDir.path), files = listOf(allowedFile.path))
    assertEquals(allowedFile.canonicalFile, scope.resolveAuthorized(allowedFile.path))
    assertEquals(insideAllowed.canonicalPath, scope.resolveAuthorized(insideAllowed.path, create = true).path)
    assertThrows(IllegalArgumentException::class.java) { scope.resolveAuthorized(blockedFile.path) }

    val envFile = File(allowedDir, ".env")
    assertThrows(IllegalArgumentException::class.java) { scope.resolveAuthorized(envFile.path, create = true) }

    val decoded = EditScope.decode(scope.encode())
    assertEquals(scope.normalized(), decoded)
    assertTrue(scope.toEnvMap().containsKey("ANDCODE_EDITABLE_DIRS"))
    assertTrue(scope.toEnvMap().containsKey("ANDCODE_EDITABLE_FILES"))
  }

  @Test
  fun workspaceAndAgentEditAuthorizedPhoneFilesInPlaceWithoutSwitchingProject(): Unit = runBlocking {
    val privateRoot = temp.newFolder("private_home")
    val externalDir = temp.newFolder("phone_docs")
    val target = File(externalDir, "note.md").apply { writeText("hello old world") }
    val untouched = File(externalDir, "secret.md").apply { writeText("stay") }

    val scope = EditScope(files = listOf(target.path))
    val workspace = Workspace(privateRoot, editScope = scope)

    val draft = Patches.propose(workspace, target.canonicalPath, "old", "new")
    val after = Patches.checkApply(workspace, draft)
    workspace.write(draft.path, after)
    assertEquals("hello new world", target.readText())

    val undone = Patches.undoText(workspace, draft)
    workspace.write(draft.path, requireNotNull(undone))
    assertEquals("hello old world", target.readText())

    assertThrows(IllegalArgumentException::class.java) {
      Patches.propose(workspace, untouched.canonicalPath, "stay", "changed")
    }
  }

  @Test
  fun readOnlyMetadataAndToolsReflectSessionEditScope() {
    val externalDir = temp.newFolder("ext_project")
    val scope = EditScope(workDir = externalDir.path)
    val meta = Agent.readOnlyMetadata(scope)
    val json = Json.parseToJsonElement(meta).jsonObject
    assertEquals(true, json["write_allowed"]?.jsonPrimitive?.boolean)
    assertEquals(externalDir.canonicalPath, json.obj("session_env").text("ANDCODE_WORK_DIR"))

    val editableTools = Agent.tools(workDirectory = false, editable = true)
    assertTrue(editableTools.any { it.jsonObject.obj("function").text("name") == "propose_patch" })
    val readOnlyTools = Agent.tools(workDirectory = false, editable = false)
    assertFalse(readOnlyTools.any { it.jsonObject.obj("function").text("name") == "propose_patch" })
  }
}

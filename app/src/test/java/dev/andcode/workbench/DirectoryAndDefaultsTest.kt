package dev.andcode.workbench

import java.io.File
import java.nio.file.Files
import dev.andcode.core.*
import dev.andcode.workbench.data.*
import dev.andcode.workbench.platform.storageRoute
import dev.andcode.workbench.platform.StorageRoute
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder

class DirectoryAndDefaultsTest {
 @get:Rule val temp=TemporaryFolder()
 private fun row(id:String="p",root:File=temp.root,origin:String="")=Rows.Project().apply{this.id=id;rootPath=root.path;originUri=origin}
 @Test fun newAndFormerDefaultsBecome272kOnce(){assertEquals(272000,initialGlobalWindow(null,false));assertEquals(272000,initialGlobalWindow(65536,false));assertEquals(272000,initialGlobalWindow(128000,false));assertEquals(65536,initialGlobalWindow(65536,true));assertEquals(128000,initialGlobalWindow(128000,true));assertEquals(98304,initialGlobalWindow(98304,false));assertEquals(272000,WorkbenchUi().contextPolicy.windowTokens)}
 @Test fun settingsWindowAppliesWithoutLegacyModelOrSessionOverrides(){val p=Rows.Profile().apply{id="p";windowTokens=128000};val s=WorkbenchUi(profiles=listOf(p),profileId="p");assertEquals(272000,s.contextPolicy.windowTokens);assertEquals(272000,s.copy(task=Rows.Task().apply{windowTokens=98304}).contextPolicy.windowTokens)}
 @Test fun storageAuthorizationUsesSpecialAccessFromAndroid11(){assertEquals(StorageRoute.LEGACY,storageRoute(26));assertEquals(StorageRoute.LEGACY,storageRoute(29));assertEquals(StorageRoute.SPECIAL,storageRoute(30));assertEquals(StorageRoute.SPECIAL,storageRoute(35))}
 @Test fun unboundConversationNeverBecomesWritableBecauseAFolderExists(){val r=row(DirectoryScope.BROWSE_PREFIX+"id");assertFalse(DirectoryScope.selected(r));assertTrue(WorkbenchUi(project=r).browseOnly);assertThrows(IllegalArgumentException::class.java){DirectoryScope.requireSelected(r)}}
 @Test fun explicitBindingAndExistingProjectsAreWritableWorkCopies(){assertTrue(DirectoryScope.selected(row()));assertTrue(DirectoryScope.selected(row(DirectoryScope.BROWSE_PREFIX+"id",origin="content://tree/selected")))}
 @Test fun rootsMustStayInTheManagedPrivateDirectory(){val managed=temp.newFolder();val root=File(managed,"id/project").apply{mkdirs()};assertEquals(root,DirectoryScope.privateRoot(managed,row(root=root)));assertThrows(IllegalArgumentException::class.java){DirectoryScope.privateRoot(managed,row(root=temp.newFolder()))};assertThrows(IllegalArgumentException::class.java){DirectoryScope.privateRoot(managed,row(root=managed))}}
 @Test fun symlinkWorkspaceIsRejectedEvenIfItPointsInsideManagedStorage(){val managed=temp.newFolder();val real=File(managed,"real").apply{mkdir()};val link=File(managed,"alias");Files.createSymbolicLink(link.toPath(),real.toPath());assertThrows(IllegalArgumentException::class.java){DirectoryScope.privateRoot(managed,row(root=link))}}
 @Test fun projectFolderIsShallowAndFoldersComeFirst():Unit=runBlocking{val files=listOf("Readme.md","src/Main.kt","src/deeper/Util.kt","docs/guide.md");val root=projectFolder(files,"","","");assertEquals(setOf("src","docs"),root.take(2).map{it.path}.toSet());assertEquals("Readme.md",root.last().path);assertEquals(listOf("src/deeper","src/Main.kt"),projectFolder(files,"src","","").map{it.path})}
 @Test fun filenameSearchReturnsOnlyMatchingFilesWithinTheFolder():Unit=runBlocking{val files=listOf("src/Main.kt","tests/Main.kt","src/MainView.kt");assertEquals(listOf("src/Main.kt","src/MainView.kt"),projectFolder(files,"src","Main","").map{it.path})}
 @Test fun phoneReferenceIdsSurviveExistingDraftSerialization(){val key=DeviceRef("primary","代码/Main.kt").key;assertEquals(listOf("local.kt",key),ComposerDraft.decode("question",ComposerDraft("question",listOf("local.kt",key)).encodedFiles()).files)}
 @Test fun defaultHomeIsASingleWritablePrivateDirectory(){val home=row(DirectoryScope.HOME_ID);assertTrue(DirectoryScope.isHome(home));assertTrue(DirectoryScope.selected(home));assertTrue(WorkbenchUi(project=home).homeDirectory);assertFalse(WorkbenchUi(project=home).browseOnly)}
 @Test fun missingManagedWorkspaceCanBeRemovedButNotOpened(){val managed=temp.newFolder();val missing=File(managed,"missing/project");assertEquals(missing,DirectoryScope.privateRoot(managed,row(root=missing),allowMissing=true));assertThrows(IllegalArgumentException::class.java){DirectoryScope.privateRoot(managed,row(root=missing))}}

}

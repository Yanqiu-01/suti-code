package dev.andcode.workbench

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DiagnosticsStoreTest {
 @get:Rule val temp=TemporaryFolder()
 @Test fun persistsBoundedCrashTextAcrossReopen(){val dir=temp.newFolder();val store=DiagnosticsStore(dir);store.write("last-crash.txt","x".repeat(30000));assertEquals(24000,DiagnosticsStore(dir).read("last-crash.txt").length);assertFalse(File(dir,"last-crash.txt.tmp").exists())}
 @Test fun refusesArbitraryPathsAndClearsOnlyManagedFiles(){val dir=temp.newFolder();val store=DiagnosticsStore(dir);File(dir,"other.txt").writeText("keep");assertThrows(IllegalArgumentException::class.java){store.write("../secret","bad")};store.write("lifecycle.txt","state");store.write("last-crash.txt","crash");store.clear();assertEquals("",store.read("last-crash.txt"));assertEquals("keep",File(dir,"other.txt").readText())}
 @Test fun reportDoesNotContainExceptionMessagesOrFilePaths(){val error=IllegalStateException("sk-secret-key file /private/path chat PRIVATE_PROMPT",IllegalArgumentException("Bearer fixture-token"));error.stackTrace=arrayOf(StackTraceElement("dev.andcode.workbench.TaskScreen","display","/private/Source.kt",42));val text=DiagnosticText.throwable(error);assertTrue(text.contains("IllegalStateException"));assertTrue(text.contains("TaskScreen.display:42"));for(secret in listOf("sk-secret-key","/private/","PRIVATE_PROMPT","fixture-token","Bearer"))assertFalse(text.contains(secret))}
 @Test fun keepsCauseTypesAndLimitsOversizedStackTraces(){val error=IllegalArgumentException();error.stackTrace=Array(500){StackTraceElement("x".repeat(1000),"method","File",1)};assertTrue(DiagnosticText.throwable(error).length<16001);assertEquals(36,DiagnosticText.throwable(error).lineSequence().count{it.startsWith(" at ")})}
 @Test fun distinguishesLowMemoryAnrAndBothCrashKinds(){assertEquals("系统内存回收",DiagnosticText.exitReason(3));assertEquals("Java/Kotlin 崩溃",DiagnosticText.exitReason(4));assertEquals("原生崩溃",DiagnosticText.exitReason(5));assertEquals("应用无响应（ANR）",DiagnosticText.exitReason(6));assertEquals("系统未给出明确原因",DiagnosticText.exitReason(0))}
}

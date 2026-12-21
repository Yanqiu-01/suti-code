package dev.andcode.workbench

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class InterfaceFontsTest {
 @get:Rule val temporary=TemporaryFolder()
 private fun sfnt(marker:Int=0):ByteArray=ByteArrayOutputStream().also{bytes->DataOutputStream(bytes).use{out->
  out.writeInt(0x00010000);out.writeShort(3);out.writeShort(0);out.writeShort(0);out.writeShort(0)
  listOf(0x636d6170,0x68656164,0x6e616d65).forEachIndexed{i,tag->out.writeInt(tag);out.writeInt(0);out.writeInt(60+4*i);out.writeInt(4)}
  repeat(3){out.writeInt(marker)}
 }}.toByteArray()
 @Test fun installedFontIsNamedCopiedAndCanBeRestoredFromTheLibrary(){
  val directory=temporary.newFolder();val fonts=InterfaceFonts(directory);var checked=false
  val installed=fonts.install("可读字体.ttf",sfnt().inputStream()){checked=true}
  assertTrue(checked);assertEquals("可读字体",installed.name);assertArrayEquals(sfnt(),File(installed.path).readBytes())
  assertEquals(listOf(installed),InterfaceFonts(directory).entries())
 }
 @Test fun installingDifferentBytesWithTheSameNameUsesDifferentFontCacheKeys(){
  val fonts=InterfaceFonts(temporary.newFolder())
  val first=fonts.install("same.ttf",sfnt(1).inputStream()){}
  val second=fonts.install("same.ttf",sfnt(2).inputStream()){}
  assertNotEquals(first.path,second.path);assertEquals(2,fonts.entries().size)
  assertEquals(second.path,fonts.install("same.ttf",sfnt(2).inputStream()){}.path)
  assertEquals(2,fonts.entries().size)
 }
 @Test fun identicalContentWithDifferentExtensionsKeepsIndependentMetadata(){
  val fonts=InterfaceFonts(temporary.newFolder())
  val first=fonts.install("first.ttf",sfnt().inputStream()){}
  val second=fonts.install("second.otf",sfnt().inputStream()){}
  assertEquals(2,fonts.entries().size);fonts.remove(first.path);assertEquals(listOf(second),fonts.entries())
 }
 @Test fun bundledAnthropicFontsHaveValidSfntDirectories(){
  val root=listOf(File("src/main/res/font"),File("app/src/main/res/font")).first{it.isDirectory}
  val files=root.listFiles().orEmpty().filter{it.extension=="ttf"}
  assertEquals(6,files.size)
  files.forEach{InterfaceFonts.validate(it)}
 }
 @Test fun malformedFontsDoNotReplaceAnExistingEntryOrLeaveTemporaryFiles(){
  val directory=temporary.newFolder();val fonts=InterfaceFonts(directory)
  val first=fonts.install("valid.ttf",sfnt().inputStream()){}
  assertThrows(IllegalArgumentException::class.java){fonts.install("broken.otf",sfnt().copyOf(68).inputStream()){fail("platform parser must not run")}}
  assertEquals(listOf(first),fonts.entries());assertFalse(directory.listFiles()!!.any{it.extension=="tmp"})
 }
 @Test fun unsupportedFilesAndFontsOverTheLimitAreRejected(){
  val directory=temporary.newFolder();val fonts=InterfaceFonts(directory)
  assertThrows(IllegalArgumentException::class.java){fonts.install("document.txt",sfnt().inputStream()){}}
  val source=object:InputStream(){var remaining=InterfaceFonts.MAX_BYTES+1;override fun read():Int=if(remaining-->0)0 else -1;override fun read(bytes:ByteArray,off:Int,len:Int):Int{if(remaining<=0)return -1;val n=minOf(remaining,len.toLong()).toInt();bytes.fill(0,off,off+n);remaining-=n;return n}}
  assertThrows(IllegalArgumentException::class.java){fonts.install("large.ttf",source){}}
  assertTrue(fonts.entries().isEmpty());assertTrue(directory.listFiles()!!.isEmpty())
 }
 @Test fun removingOneFontPreservesOtherInstalledFontsAndSourceFiles(){
  val fonts=InterfaceFonts(temporary.newFolder());val original=temporary.newFile("source.ttf").apply{writeBytes(sfnt(1))}
  val first=original.inputStream().use{fonts.install(original.name,it){}}
  val second=fonts.install("other.otf",sfnt(2).inputStream()){}
  fonts.remove(first.path)
  assertTrue(original.isFile);assertFalse(File(first.path).exists());assertEquals(listOf(second),fonts.entries())
 }
}

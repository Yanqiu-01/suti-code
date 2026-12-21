package dev.andcode.workbench

import java.io.File
import javax.imageio.ImageIO
import org.junit.Assert.*
import org.junit.Test

class InkAssetTest {
 private val messageKinds = listOf("message_rewind", "message_fork", "message_copy", "message_edit")
 private val allKinds = lightGlyphAssets.keys

 @Test fun all47LightAndDarkFoldAssetsAreTransparentAndDistinct(){
  val root=listOf(File("src/main/res/drawable-nodpi"),File("app/src/main/res/drawable-nodpi")).first{it.isDirectory}
  assertEquals(47,allKinds.size)
  assertEquals(allKinds.toSet(), lightGlyphAssets.keys)
  assertEquals(allKinds.toSet(), darkGlyphAssets.keys)
  assertEquals(47,lightGlyphAssets.values.distinct().size)
  assertEquals(47,darkGlyphAssets.values.distinct().size)
  assertTrue(lightGlyphAssets.keys.intersect(darkGlyphAssets.keys).containsAll(allKinds))
  for(mode in listOf("light","dark")){
   val shapes=mutableListOf<ByteArray>()
   for(kind in allKinds){
    val file=File(root,"and_${mode}_$kind.png")
    assertTrue(file.name,file.isFile)
    val image=ImageIO.read(file)
    assertNotNull(file.name,image)
    assertTrue(file.name,image.colorModel.hasAlpha())
    assertEquals(file.name,256,image.width);assertEquals(file.name,256,image.height)
    val alpha=ByteArray(256*256){i->(image.getRGB(i%256,i/256) ushr 24).toByte()}
    assertTrue(file.name,alpha.indices.none{(it%256 !in 10..245 || it/256 !in 10..245) && (alpha[it].toInt() and 255)!=0})
    assertTrue(file.name,alpha.count{(it.toInt() and 255)>32}>120)
    assertTrue(shapes.none{it.contentEquals(alpha)})
    shapes+=alpha
   }
   assertEquals(mode,47,shapes.distinct().size)
  }
 }

 @Test fun allIconsUseSingleInkHierarchicalDuotoneWithoutSaturatedAccents(){
  val root=listOf(File("src/main/res/drawable-nodpi"),File("app/src/main/res/drawable-nodpi")).first{it.isDirectory}
  for(mode in listOf("light","dark")){
   val ink=if(mode=="light") 0x2b2a27 else 0xe6e4dd
   for(kind in allKinds){
    val image=ImageIO.read(File(root,"and_${mode}_$kind.png"))
    val pixels=image.getRGB(0,0,256,256,null,0,256).filter{(it ushr 24) > 0}
    val colors=pixels.map{it and 0xffffff}.toSet()
    assertEquals("$mode/$kind",setOf(ink),colors)
   }
   for(kind in listOf("folder","file","terminal","image","menu","workspace","brand","chat","new")){
    val image=ImageIO.read(File(root,"and_${mode}_$kind.png"))
    val alphas=image.getRGB(0,0,256,256,null,0,256).map{it ushr 24}
    assertTrue("$mode/$kind missing duotone fill layer",alphas.count{it in 20..65} > 500)
    assertTrue("$mode/$kind missing primary stroke",alphas.count{it == 255} > 500)
   }
  }
 }
}

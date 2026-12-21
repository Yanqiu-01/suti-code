package dev.andcode.core

import org.junit.Assert.*
import org.junit.Test

class NumberedDiffTest {
 @Test fun coordinatesSurviveHiddenLinesAndInsertedRows(){
  val old=(1..50).map{"line-$it"};val next=old.toMutableList().apply{add(4,"added");set(40,"changed")}
  val d=numberedDiff(old.joinToString("\n"),next.joinToString("\n"))
  assertEquals(2,d.added);assertEquals(1,d.removed);assertEquals(2,d.rows.count{it.sign=='@'})
  assertEquals(DiffRow('-',"line-40",40,null),d.rows.single{it.sign=='-'})
  assertEquals(DiffRow('+',"changed",null,41),d.rows.single{it.text=="changed"})
  for(row in d.rows){row.oldLine?.let{assertEquals(old[it-1],row.text)};row.newLine?.let{assertEquals(next[it-1],row.text)}}
 }
 @Test fun emptyAndTrailingNewlineHaveNoPhantomTargets(){
  val d=numberedDiff(null,"文\n\n尾\n")
  assertEquals(3,d.added);assertEquals(listOf(1,2,3),d.rows.mapNotNull{it.newLine})
  assertTrue(d.rows.all{it.oldLine==null});assertTrue(numberedDiff(null,"").rows.single().newLine==null)
  val changed=numberedDiff("a\n","a");assertTrue(changed.rows.last().noEol);assertEquals(1,changed.removed)
  val del=numberedDiff("a\nx\nb\n","a\nb\n");assertEquals(DiffRow(' ',"b",3,2),del.rows.last())
 }
 @Test fun largeFallbackShowsWholeLinesOnBothSides(){
  val a=(1..1500).joinToString("\n"){"row-$it"};val b=a.replace("row-1\n","row-ONE\n").replace("row-1500","tail")
  val d=numberedDiff(a,b);assertTrue(d.coarse);assertEquals(1500,d.removed)
  assertEquals("row-ONE",d.rows[1501].text);assertEquals(1500,d.rows.last().newLine)
  val small=numberedDiff(a,a.replace("row-700\n","row-X\n"));assertFalse(small.coarse);assertEquals("row-X",small.rows.single{it.sign=='+'}.text)
 }
}

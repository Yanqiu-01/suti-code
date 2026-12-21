package dev.andcode.workbench

import kotlin.math.abs

internal data class ScreenMode(val id:Int,val width:Int,val height:Int,val hz:Float)

/** Request a real display mode at the current resolution; never create a timer-driven render loop. */
internal object RefreshRatePolicy {
 const val TARGET_HZ=120f
 fun choose(current:ScreenMode,modes:List<ScreenMode>):ScreenMode? {
  val compatible=modes.filter{it.id>0&&it.width==current.width&&it.height==current.height&&it.hz.isFinite()&&it.hz in 20f..500f}
  if(compatible.isEmpty())return null
  return compatible.minWithOrNull(compareBy<ScreenMode>{abs(it.hz-TARGET_HZ)}.thenByDescending{it.hz}.thenBy{if(it.id==current.id)0 else 1}.thenBy{it.id})
 }
}

internal data class DisplaySnapshot(val requestedHz:Float=0f,val observedHz:Float=0f,val modeId:Int=0,val width:Int=0,val height:Int=0,val availableHz:List<Float> = emptyList())

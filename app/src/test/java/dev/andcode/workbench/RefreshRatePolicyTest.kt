package dev.andcode.workbench

import org.junit.Assert.*
import org.junit.Test

class RefreshRatePolicyTest {
 private fun mode(id:Int,hz:Float,w:Int=1080,h:Int=2400)=ScreenMode(id,w,h,hz)
 @Test fun requestsNative120AtTheCurrentResolution(){val current=mode(1,60f);val native=mode(2,120f);assertEquals(native,RefreshRatePolicy.choose(current,listOf(current,native,mode(3,144f))))}
 @Test fun toleratesFractionalPanelRefreshRates(){val current=mode(1,59.94f);assertEquals(119.88f,RefreshRatePolicy.choose(current,listOf(current,mode(2,119.88f),mode(3,90f)))!!.hz)}
 @Test fun keepsResolutionAndNeverSelectsAnUnrelated120Mode(){val current=mode(1,60f);val fallback=mode(2,90f);assertEquals(fallback,RefreshRatePolicy.choose(current,listOf(current,fallback,mode(3,120f,1440,3200))))}
 @Test fun doesNotInventHighRefreshOnASixtyHertzPanel(){val sixty=mode(1,60f);assertEquals(sixty,RefreshRatePolicy.choose(sixty,listOf(sixty)))}
 @Test fun malformedAndMissingModesDoNotCrash(){assertNull(RefreshRatePolicy.choose(mode(1,60f),emptyList()));assertNull(RefreshRatePolicy.choose(mode(1,60f),listOf(mode(1,Float.NaN),mode(2,Float.POSITIVE_INFINITY),mode(0,120f),mode(3,0f))))}
 @Test fun equalRateModesPreferTheExistingMode(){val current=mode(2,120f);assertEquals(current,RefreshRatePolicy.choose(current,listOf(mode(1,120f),current)))}
 @Test fun rotatedOrChangedDisplayDimensionsAreReevaluated(){val portrait=mode(1,60f);val landscape=mode(3,60f,2400,1080);val modes=listOf(portrait,mode(2,120f),landscape,mode(4,120f,2400,1080));assertEquals(2,RefreshRatePolicy.choose(portrait,modes)!!.id);assertEquals(4,RefreshRatePolicy.choose(landscape,modes)!!.id)}
}

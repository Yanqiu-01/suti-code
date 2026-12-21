package dev.andcode.workbench

import dev.andcode.core.ContextPolicy
import dev.andcode.workbench.data.Rows
import org.junit.Assert.*
import org.junit.Test

class WindowSettingsTest {
 private fun profile(id:String,n:Int?)=Rows.Profile().apply{this.id=id;windowTokens=n}
 private fun task(id:String,n:Int?)=Rows.Task().apply{this.id=id;windowTokens=n}
 @Test fun customExactNumbersAndConvenientSuffixes(){for((s,v) in mapOf(" 98304 " to 98304,"262,144" to 262144,"4k" to 4000,"1.5M" to 1500000,"3M" to 3000000,"2048M" to 2048000000,"1.024K" to 1024, "1024" to 1024)){assertEquals(s,v,parseWindow(s,true).value);assertTrue(parseWindow(s,false).valid)}}
 @Test fun onlyAnOptionalFieldMayInherit(){assertNull(parseWindow(" ",true).value);assertTrue(parseWindow("",true).valid);assertFalse(parseWindow("",false).valid)}
 @Test fun invalidAndOverflowValuesNeverBecomeAnotherValidNumber(){for(s in listOf("1 2","-4000","10x0","1,00,000","1.1111k","0","1023","2148M","1e6","9999999999999999999999999999999"))assertFalse(s,parseWindow(s,true).valid)}
 @Test fun everyConversationAndModelUsesTheSingleGlobalContextPolicy(){
  val global=ContextPolicy(272000,false,70,4)
  val profiles=listOf(Rows.Profile().apply{id="a";windowTokens=64000},Rows.Profile().apply{id="b";windowTokens=200000})
  val tasks=listOf(Rows.Task().apply{id="small";windowTokens=41001},Rows.Task().apply{id="large";windowTokens=900000})
  for(profile in profiles)for(task in tasks){
   val state=WorkbenchUi(profiles=profiles,profileId=profile.id,task=task,defaultPolicy=global)
   assertEquals(global,state.contextPolicy)
   assertEquals(global,state.resolvedWindow.policy)
  }
 }
 @Test fun noOverflowInLimitsOrUsageMeter(){val p=ContextPolicy(Int.MAX_VALUE,true,95,0);assertEquals(2040109464,p.triggerTokens);assertEquals(p.triggerTokens,p.requestLimit);assertEquals(200L,usagePercent(2000000000,1000000000));assertTrue(WorkbenchUi().contextTokens>0)}
}

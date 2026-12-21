package dev.andcode.workbench

import org.junit.Assert.*
import org.junit.Test

class BackgroundNetworkStateTest {
 @Test fun liveSystemBlockedSignalTakesPriorityOverConnectivity(){assertTrue(BackgroundNetworkState(connected=true).warning(true).contains("系统已限制"))}
 @Test fun distinguishesMissingNetworkAndMeteredDataSaver(){
  assertTrue(BackgroundNetworkState().warning(false).contains("当前网络不可用"))
  assertTrue(BackgroundNetworkState(connected=true,validated=false).warning(false).contains("未通过互联网验证"))
  assertTrue(BackgroundNetworkState(connected=true,validated=true,metered=true,dataRestricted=true).warning(false).contains("后台数据"))
  assertEquals("",BackgroundNetworkState(connected=true,validated=true,metered=false,dataRestricted=true).warning(false))
 }
 @Test fun reportsDozeOnlyWhenNotExempt(){
  assertTrue(BackgroundNetworkState(connected=true,validated=true,deviceIdle=true).warning(false).contains("Doze"))
  assertEquals("",BackgroundNetworkState(connected=true,validated=true,deviceIdle=true,batteryExempt=true).warning(false))
 }
 @Test fun diagnosticContainsOnlyFixedFlagsAndNoConnectionIdentifiers(){
  val text=BackgroundNetworkState(connected=true,metered=true,batteryExempt=true).diagnostic()
  assertTrue(text.contains("batteryExempt=true"));assertTrue(text.contains("metered=true"));assertFalse(text.contains("SSID"));assertFalse(text.contains("http"))
 }
}

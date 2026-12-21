package dev.andcode.workbench

import dev.andcode.core.ContextPolicy
import java.math.BigDecimal
import java.util.Locale

data class EffectiveWindow(val policy:ContextPolicy)

/** Every model and conversation uses the single context policy edited in Settings. */
fun resolveWindow(default:ContextPolicy)=EffectiveWindow(default)

data class WindowInput(val value:Int?,val error:String?=null) { val valid get()=error==null }
/** Blank inherits only where there is a parent. K and M are decimal, not binary. */
fun parseWindow(raw:String,inherit:Boolean):WindowInput {
 val text=raw.trim().uppercase(Locale.ROOT)
 if(text.isEmpty())return if(inherit)WindowInput(null) else WindowInput(null,"请填写窗口容量")
 if(text.length>30)return WindowInput(null,"数值过大")
 val match=Regex("([0-9]+(?:\\.[0-9]+)?|[0-9]{1,3}(?:,[0-9]{3})+)([KM]?)").matchEntire(text)
   ?:return WindowInput(null,"请输入整数 tokens，或写成 32k、1.5M")
 val scale=when(match.groupValues[2]){"K"->3;"M"->6;else->0}
 val number=runCatching{BigDecimal(match.groupValues[1].replace(",","")).movePointRight(scale).intValueExact()}.getOrNull()
 return if(number!=null && number>=ContextPolicy.MIN_WINDOW)WindowInput(number)
        else WindowInput(null,"须为 ${ContextPolicy.MIN_WINDOW}–${Int.MAX_VALUE} 之间的整数 tokens")
}

fun usagePercent(used:Int,window:Int):Long=used.toLong().coerceAtLeast(0)*100/window.coerceAtLeast(1)
fun tokensText(n:Int):String=String.format(Locale.US,"%,d",n)

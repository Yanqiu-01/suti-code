package dev.andcode.workbench

import dev.andcode.core.ContextPolicy

/** Upgrade legacy 64k and untouched 128k defaults; preserve values explicitly saved in Settings. */
internal fun initialGlobalWindow(saved:Int?,explicitlySet:Boolean):Int = when {
 saved==null->ContextPolicy.DEFAULT_WINDOW
 !explicitlySet && saved in setOf(65_536,128_000)->ContextPolicy.DEFAULT_WINDOW
 else->saved.coerceAtLeast(ContextPolicy.MIN_WINDOW)
}

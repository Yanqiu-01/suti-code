package dev.andcode.workbench

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.WindowManager

/** Use the real overlay window's display metrics, not the non-visual Service context. */
internal fun taskOverlayWindowContext(context: Context): Context? {
  if (Build.VERSION.SDK_INT < 30) return context
  val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
    ?: return null
  return context.createDisplayContext(display)
    .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
}

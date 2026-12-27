package dev.andcode.workbench

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsPageTest {
  @Test fun allCurrentTitlesRoundTrip() {
    for (page in SettingsPage.entries) assertEquals(page, SettingsPage.fromTitle(page.title))
  }

  @Test fun oldTitlesAndUnknownDestinations() {
    assertEquals(SettingsPage.PHONE_TOOLS, SettingsPage.fromTitle("手机与网络"))
    assertEquals(SettingsPage.DIAGNOSTICS, SettingsPage.fromTitle("运行诊断 / 刷新率"))
    assertEquals(SettingsPage.HOME, SettingsPage.fromTitle("未知页面"))
  }
}

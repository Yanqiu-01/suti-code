package dev.andcode.core

import org.junit.Assert.*
import org.junit.Test

class ImageMemoryLimitsTest {
 @Test fun imageJsonIsBoundedEvenWithoutContentLength() {
  val json = """{"data":[{"b64_json":"YQ=="}]}""".toByteArray()
  assertTrue(ImageApiClient.readImageJson(json.inputStream(), json.size).containsKey("data"))
  assertThrows(java.io.IOException::class.java) {
   ImageApiClient.readImageJson(json.inputStream(), json.size - 1)
  }
 }

 @Test fun imageBase64ChecksDecodedBudgetAndAllowsLineWraps() {
  assertArrayEquals(byteArrayOf(97), ImageApiClient.decodeImageBase64("YQ\n==", 1))
  assertThrows(IllegalArgumentException::class.java) { ImageApiClient.decodeImageBase64("YWJj", 2) }
  assertThrows(IllegalArgumentException::class.java) { ImageApiClient.decodeImageBase64("Y!Q==", 8) }
 }

 @Test fun defaultImageTransportIsShared() {
  assertSame(ImageApiClient.defaultHttp(), ImageApiClient.defaultHttp())
 }
}

package dev.andcode.core

import java.util.Base64
import java.util.UUID

/** A draft holds a private opaque key, never the picker URI or the image bytes. */
object ImageReference {
 private const val PREFIX="/@photo/"
 private val key=Regex("/@photo/[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}\\.[a-z0-9]{2,5}")
 private val extensions=setOf("jpg","jpeg","jpe","png","webp","gif","bmp","heic","heif","avif","jfif")
 private val videos=setOf("mp4","mov","m4v","webm","mkv","3gp","avi","mpeg","mpg","3gpp")
 fun video(path:String)=path.substringAfterLast('.',"").lowercase() in videos
 fun media(path:String)=matches(path)||video(path)
 fun newPhoto(extension:String="jpg"):String {
  val id=PREFIX+UUID.randomUUID()+"."+extension.lowercase()
  require(isStored(id));return id
 }
 fun isStored(id:String)=key.matches(id)&&media(id)
 fun isPhoto(id:String)=isStored(id)&&matches(id)
 fun matches(path:String)=path.substringAfterLast('.',"").lowercase() in extensions
}

/** Kept outside Message and its Room JSON; only serialized into the active request. */
class TurnPicture private constructor(internal val url:String, internal val sizeBytes:Int, internal val ownerId:String) {
 constructor(jpeg:ByteArray):this("data:image/jpeg;base64,"+Base64.getEncoder().encodeToString(jpeg),jpeg.size,"") {
  require(jpeg.size>=4 && jpeg[0]==(-1).toByte() && jpeg[1]==(-40).toByte() &&
   jpeg[jpeg.size-2]==(-1).toByte() && jpeg.last()==(-39).toByte()) { "图片编码失败" }
 }
 internal fun ownedBy(id:String)=TurnPicture(url,sizeBytes,id)
}

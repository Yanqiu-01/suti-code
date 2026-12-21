package dev.andcode.workbench.platform

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.Settings
import dev.andcode.core.*

internal enum class StorageRoute { LEGACY, SPECIAL }
internal fun storageRoute(sdk:Int)=if(sdk>=30)StorageRoute.SPECIAL else StorageRoute.LEGACY
internal class PhoneStorage(private val context:Context) {
 val appContext get()=context.applicationContext
 fun granted():Boolean=if(Build.VERSION.SDK_INT>=30)Environment.isExternalStorageManager() else context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)==PackageManager.PERMISSION_GRANTED
 // Browsing and attachment selection stay read-only on legacy Android.
 fun editGranted():Boolean = granted() && (Build.VERSION.SDK_INT>=30 ||
  context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)==PackageManager.PERMISSION_GRANTED)
 fun settingsIntents():List<Intent> = if(Build.VERSION.SDK_INT>=30)listOf(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,Uri.fromParts("package",context.packageName,null)),Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) else emptyList()
 @Suppress("DEPRECATION") fun volumes():List<DeviceVolume> {
  if(!granted())return emptyList()
  if(Build.VERSION.SDK_INT>=30){return context.getSystemService(StorageManager::class.java).storageVolumes.mapNotNull{v->
   if(v.state !in setOf(Environment.MEDIA_MOUNTED,Environment.MEDIA_MOUNTED_READ_ONLY))return@mapNotNull null
   val id=if(v.isPrimary)"primary" else v.uuid?:return@mapNotNull null
   v.directory?.takeIf{DeviceRef.validVolume(id)}?.let{DeviceVolume(id,if(v.isPrimary)"手机存储" else v.getDescription(context),it)}
  }.distinctBy{it.id}}
  // API 26–29: there is no public StorageVolume.directory. SAF also accepts removable storage.
  return listOf(DeviceVolume("primary","手机存储",Environment.getExternalStorageDirectory()))
 }
 val library=DeviceLibrary(::granted,::volumes)
 companion object {
  fun initialDirectory(volume:String,path:String):Uri?=if(DeviceRef.validVolume(volume)&&DeviceRef.safePath(path))DocumentsContract.buildDocumentUri("com.android.externalstorage.documents","$volume:$path") else null
  fun sourcePrefix(uri:String):String?=runCatching{val u=Uri.parse(uri);require(u.authority=="com.android.externalstorage.documents");val id=DocumentsContract.getTreeDocumentId(u);require(':' in id);val volume=id.substringBefore(':');val dir=id.substringAfter(':');require(DeviceRef.validVolume(volume)&&DeviceRef.safePath(dir));DeviceRef.PREFIX+volume+"/"+(if(dir.isBlank())"" else "$dir/")}.getOrNull()
 }
}

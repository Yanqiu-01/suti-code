package dev.andcode.workbench.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.KeyPermanentlyInvalidatedException
import java.security.GeneralSecurityException
import java.security.UnrecoverableKeyException
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SecretVault {
 private companion object {
  const val LEGACY = "workbench.api.aes.v1"
  const val RECOVERY = "workbench.api.aes.v2"
  val keyLock = Any()
 }

 private fun key(alias:String,create:Boolean):SecretKey = synchronized(keyLock) {
  val store=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
  val existing=store.getKey(alias,null)
  if(existing is SecretKey)return@synchronized existing
  if(existing!=null || !create)throw UnrecoverableKeyException("本地密钥不可用")
  KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply {
   init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setRandomizedEncryptionRequired(true).build())
  }.generateKey()
 }

 private fun encryptWith(alias:String,id:String,plain:String):String {
  val cipher=Cipher.getInstance("AES/GCM/NoPadding")
  cipher.init(Cipher.ENCRYPT_MODE,key(alias,true))
  cipher.updateAAD(id.toByteArray(Charsets.UTF_8))
  return Base64.encodeToString(cipher.iv,Base64.NO_WRAP)+":"+Base64.encodeToString(cipher.doFinal(plain.toByteArray(Charsets.UTF_8)),Base64.NO_WRAP)
 }

 fun encrypt(id:String,plain:String):String =
  try { encryptWith(LEGACY,id,plain) }
  catch (_: KeyPermanentlyInvalidatedException) { "v2:"+encryptWith(RECOVERY,id,plain) }
  catch (_: UnrecoverableKeyException) { "v2:"+encryptWith(RECOVERY,id,plain) }

 fun decrypt(id:String,encrypted:String):String {
  val recovery=encrypted.startsWith("v2:")
  val parts=encrypted.removePrefix("v2:").split(':',limit=3)
  require(parts.size==2) { "密钥数据无效，请重新输入" }
  return try {
   val cipher=Cipher.getInstance("AES/GCM/NoPadding")
   cipher.init(Cipher.DECRYPT_MODE,key(if(recovery)RECOVERY else LEGACY,false),GCMParameterSpec(128,Base64.decode(parts[0],Base64.NO_WRAP)))
   cipher.updateAAD(id.toByteArray(Charsets.UTF_8))
   cipher.doFinal(Base64.decode(parts[1],Base64.NO_WRAP)).toString(Charsets.UTF_8)
  } catch (e:GeneralSecurityException) {
   throw IllegalStateException("本地密钥无法解密，请重新输入并保存",e)
  } catch (e:IllegalArgumentException) {
   throw IllegalStateException("密钥数据无效，请重新输入并保存",e)
  }
 }
}

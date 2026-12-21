package dev.andcode.workbench.data

import dev.andcode.core.*
import java.util.concurrent.Callable

internal fun Rows.Profile.connectionIdentity():ProfileIdentity? = runCatching {
 val proto=Protocol.valueOf(protocol)
 ProfileIdentity(Urls.base(baseUrl,proto).toString().trimEnd('/'),proto,ModelCatalog.decode(modelsJson,model).toSet())
}.getOrNull()

internal class ProfileChoice(val profile:ImportedProfile,val allowParallel:Boolean=false)

internal fun WorkbenchDatabase.insertProfiles(choices:List<ProfileChoice>,encrypt:(String,String)->String):Int = runInTransaction(Callable {
 val dao=store()
 val seen=dao.profiles().mapNotNull{it.connectionIdentity()}.toMutableSet()
 var count=0
 for(choice in choices){
  val profile=choice.profile
  if(!seen.add(profile.identity()) && !choice.allowParallel)continue
  val modelIds=ModelCatalog.normalize(profile.models)
  require(modelIds.isNotEmpty() && profile.name.isNotBlank() && profile.apiKey.isNotBlank() && profile.apiKey.all{it.code in 33..126})
  Urls.endpoint(profile.baseUrl,profile.protocol,modelIds.first())
  val localId=newId()
  val encrypted=encrypt(localId,profile.apiKey)
  dao.putProfile(Rows.Profile().apply {
   id=localId;name=profile.name;baseUrl=profile.baseUrl;protocol=profile.protocol.name
   model=modelIds.first();modelsJson=ModelCatalog.encode(modelIds);reasoningEffort="high";encryptedKey=encrypted
  })
  count++
 }
 count
})

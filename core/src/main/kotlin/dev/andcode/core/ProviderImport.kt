package dev.andcode.core

import kotlinx.serialization.json.*

// External ids are labels, never primary keys in the local database.
class ImportedProfile(
 val name:String, val baseUrl:String, val apiKey:String, val models:List<String>,
 val protocol:Protocol, val inferred:Boolean, val notes:List<String>
) {
 fun withProtocol(value:Protocol)=ImportedProfile(name,baseUrl,apiKey,models,value,false,notes)
 fun identity()=ProfileIdentity(baseUrl,protocol,models.toSet())
 override fun toString()="ImportedProfile(${models.size} models, $protocol)"
}

data class ProfileIdentity(val baseUrl:String,val protocol:Protocol,val models:Set<String>)
class ProviderPreview(val profiles:List<ImportedProfile>, val skipped:Map<String,Int>)

object ProviderImport {
 private fun norm(s:String)=s.lowercase().filter{it.isLetterOrDigit()}
 private val urlFields=listOf("baseurl","apibaseurl","apiurl","apibase","baseuri","endpointurl","endpoint","url","serverurl","接口地址","地址")
 private val keyFields=listOf("apikey","accesskey","apitoken","accesstoken","token","key","密钥")
 private val modelFields=listOf("defaultmodelid","defaultmodel","modelid","model","modelname","modelids","models","modellist","模型id","默认模型","模型列表","模型")
 private val labels=listOf("name","providername","displayname","label","title","名称","供应商名称","供应商")
 private val ids=listOf("providerid","id","provider","编号")
 private val protocols=listOf("protocol","apiprotocol","apitype","wireapi","协议")
 private val responseFlags=listOf("useresponseapi","useresponsesapi","useresponses","responsesapi")
 private val enabled=listOf("enabled","isenabled","active","isactive","启用")
 private val disabled=listOf("disabled","isdisabled","停用")
 private val fields=urlFields+keyFields+modelFields+labels+ids+protocols+responseFlags+enabled+disabled+"type"
 private val groups=setOf("providers","modelproviders","apiproviders","connections","profiles","供应商","模型连接")
 private val no=setOf("false","0","no","off","disabled","否")
 private val yes=setOf("true","1","yes","on","enabled","是")
 private val delimiter=Regex("[,，;；\\n]")
 private fun JsonElement?.str()=(this as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
 private fun Map<String,JsonElement>.firstText(names:List<String>)=names.firstNotNullOfOrNull {this[it].str().ifBlank{null}}.orEmpty()
 private fun Map<String,JsonElement>.off()=firstText(enabled).lowercase() in no || firstText(disabled).lowercase() in yes
 private fun JsonObject.normal()=entries.associate{norm(it.key) to it.value}
 private fun Map<String,JsonElement>.has(names:List<String>)=names.any{containsKey(it)}
 private fun emptyValue(s:String)=s.isBlank() || s.all{it=='*'||it=='•'} || s.startsWith("\${") || s.startsWith("<") && s.endsWith('>') || s.lowercase() in setOf("null","undefined","[redacted]")

 fun parse(input:String):ProviderPreview {
  val raw=input.trim().removePrefix("\uFEFF").trim()
  val entries=mutableListOf<ImportedProfile>()
  val skips=linkedMapOf<String,Int>()
  fun skip(reason:String){skips[reason]=(skips[reason]?:0)+1}
  fun record(f:Map<String,JsonElement>,label:String){
   if(f.off())return skip("已停用")
   val key=f.firstText(keyFields)
   val url=f.firstText(urlFields)
   if(emptyValue(key)||emptyValue(url))return skip("缺少地址或密钥")
   if(key.any{it.code !in 33..126})return skip("密钥格式不符")
   val kind=norm(f["type"].str())
   val wire=norm(f.firstText(protocols))
   val mode=f.firstText(responseFlags).lowercase()
   val path=url.trimEnd('/').lowercase()
   val explicit=when {
    wire in setOf("response","responses","responsesapi","openairesponses","openairesponse") -> Protocol.RESPONSES
    wire in setOf("chat","chatcompletion","chatcompletions","openaichat","openaichatcompletions","completions") -> Protocol.CHAT
    wire in setOf("claude","anthropic","messages","claudemessages","anthropicmessages") -> Protocol.CLAUDE
    wire in setOf("gemini","google","googlegemini","geminiai","generatecontent") -> Protocol.GEMINI
    wire !in setOf("","openai","openaicompatible","openai兼容") -> return skip("协议不兼容")
    mode in yes || kind in setOf("responses","openairesponses") -> Protocol.RESPONSES
    mode in no -> Protocol.CHAT
    kind in setOf("claude","anthropic") -> Protocol.CLAUDE
    kind in setOf("google","gemini","googlegemini") -> Protocol.GEMINI
    path.endsWith("/responses") -> Protocol.RESPONSES
    path.endsWith("/chat/completions") -> Protocol.CHAT
    path.endsWith("/messages") -> Protocol.CLAUDE
    path.contains(":generatecontent") || path.contains(":streamgeneratecontent") || path.contains("generativelanguage.googleapis.com") -> Protocol.GEMINI
    kind in setOf("vertexai","azureopenai") -> return skip("协议不兼容")
    else -> null
   }
   val base=try{Urls.base(url,explicit?:Protocol.CHAT)}catch(_:Exception){return skip("地址无效")}
   val notes=mutableListOf<String>()
   val models=linkedSetOf<String>()
   var invalid=0
   fun model(m:JsonElement){
    when(m){
     is JsonArray -> m.forEach{model(it)}
     is JsonObject -> {
      val row=m.normal()
      if(row.off() || norm(row["type"].str()) in setOf("image","embedding","embeddings","audio","video","rerank","tts")){invalid++;return}
      val id=row.firstText(listOf("modelid","model","id","name","模型id"))
      if(id.isNotBlank())model(JsonPrimitive(id))
      else m.forEach{(k,v)->if(v is JsonObject && !v.normal().off())model(JsonPrimitive(k))}
     }
     is JsonPrimitive -> m.str().split(delimiter).forEach{part->
      val id=part.trim()
      if(!emptyValue(id)){
       if(id==key || runCatching{ModelCatalog.normalize(listOf(id))}.isFailure)invalid++ else models.add(id)
      }
     }
    }
   }
   modelFields.forEach{k->f[k]?.let{model(it)}}
   if(models.isEmpty())return skip(if(invalid>0)"没有兼容的模型" else "缺少模型")
   if(runCatching{ModelCatalog.normalize(models.toList())}.isFailure)return skip("模型列表超出当前容量")
   if(invalid>0)notes+="已略过 $invalid 个停用或不兼容的模型"
   if(listOf("customheaders","headers","custombodies").any{field->when(val v=f[field]){is JsonObject->v.isNotEmpty();is JsonArray->v.isNotEmpty();else->v.str().isNotBlank()}})notes+="自定义请求头或请求体未导入"
   val sourceId=f.firstText(ids)
   val name=f.firstText(labels).ifBlank{sourceId}.ifBlank{label}.ifBlank{base.host}
   if(name==key || name.any{it.isISOControl()} || (key.length>=8 && (name.contains(key)||base.toString().contains(key)||models.any{it.contains(key)})))return skip("字段与密钥重叠")
   val profile=ImportedProfile(name,base.toString().trimEnd('/'),key,models.toList(),explicit?:Protocol.CHAT,explicit==null,notes)
   if(entries.any{it.apiKey==key && it.identity()==profile.identity()})return skip("文件内重复")
   entries.add(profile)
  }
  fun visit(e:JsonElement,label:String="",inGroup:Boolean=false){
   when(e){
    is JsonArray -> e.forEach{visit(it,"",inGroup)}
    is JsonObject -> {
     val f=e.normal()
     val collections=e.filterKeys{norm(it) in groups}.values.filter{it is JsonArray || it is JsonObject}
     if(collections.isNotEmpty()) {collections.forEach{visit(it,"",true)};return}
     val config=listOf("config","configuration","options","settings","connection").mapNotNull{f[it] as? JsonObject}.map{it.normal()}.firstOrNull{it.has(urlFields)||it.has(keyFields)}
     val row=if(config!=null && !f.has(urlFields) && !f.has(keyFields))config+f else f
     if(row.has(urlFields)||row.has(keyFields)){
      if(inGroup || row.has(modelFields) || row.has(urlFields)&&row.has(keyFields))record(row,label)
      return
     }
     if(inGroup && f.has(modelFields) && (f.has(labels) || f.has(ids))) {record(f,label);return}
     e.forEach{(k,v)->if(v is JsonArray||v is JsonObject)visit(v,k,inGroup)}
    }
    is JsonPrimitive -> Unit
   }
  }
  if(raw.startsWith('{') || raw.startsWith('[')){
   val tree=try{Json.parseToJsonElement(raw)}catch(_:IllegalArgumentException){return ProviderPreview(emptyList(),mapOf("JSON 格式有误" to 1))}
   visit(tree)
  }else textRows(raw).forEach{record(it.first,it.second)}
  if(entries.isEmpty()&&skips.isEmpty())skip("未识别到供应商配置")
  return ProviderPreview(entries,skips)
 }

 private fun cells(line:String,separator:Char):List<String>{
  val out=mutableListOf<String>();val cell=StringBuilder();var quote=false;var i=0
  while(i<line.length){val c=line[i++]
   when{
    c=='"' && quote && line.getOrNull(i)=='"' -> {cell.append(c);i++}
    c=='"' -> quote=!quote
    c==separator && !quote -> {out+=cell.toString().trim();cell.clear()}
    else -> cell.append(c)
   }
  }
  if(quote)return emptyList()
  out+=cell.toString().trim();return out
 }
 private fun textRows(raw:String):List<Pair<Map<String,JsonElement>,String>> {
  val lines=raw.lines().map{it.trim()}.filterNot{it.startsWith('#') || it.startsWith("//")}
  val first=lines.firstOrNull{it.isNotBlank()}?:return emptyList()
  val separator=listOf('\t',',',';','|').firstOrNull{c->
   val cols=cells(first,c).map(::norm);cols.any{it in urlFields} && cols.any{it in keyFields}
  }
  if(separator!=null){
   val keys=cells(first,separator).map(::norm)
   return lines.dropWhile{it!=first}.drop(1).filter{it.isNotBlank()}.map {line->
    val values=cells(line,separator)
    (if(values.size!=keys.size)emptyMap() else keys.zip(values).associate{it.first to JsonPrimitive(it.second)}) to ""
   }
  }
  val rows=mutableListOf<Pair<Map<String,JsonElement>,String>>()
  val blocks=linkedMapOf<String,MutableMap<String,JsonElement>>()
  fun flush(){blocks.forEach{(prefix,row)->if(row.has(urlFields)||row.has(keyFields))rows+=row to prefix};blocks.clear()}
  val field=Regex("^([^=:：]+?)\\s*[=:：]\\s*(.*)$")
  val suffixes=fields.sortedByDescending{it.length}
  for(line in lines){
   if(line.isBlank() || line=="---"){flush();continue}
   val match=field.matchEntire(line.removePrefix("export "))?:continue
   val source=match.groupValues[1].trim();val normalized=norm(source)
   val k=suffixes.firstOrNull{normalized==it}?:suffixes.firstOrNull{normalized.endsWith(it) && source.any{c->c=='_'||c=='-'}}?:continue
   val prefix=normalized.removeSuffix(k)
   val block=blocks.getOrPut(prefix){linkedMapOf()}
   if(k in block){rows+=block.toMap() to prefix;block.clear()}
   val value=match.groupValues[2].trim().removeSurrounding("\"").removeSurrounding("'")
   block[k]=JsonPrimitive(value)
  }
  flush();return rows
 }
}

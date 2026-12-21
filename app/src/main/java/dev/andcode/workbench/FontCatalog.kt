package dev.andcode.workbench

import okhttp3.HttpUrl.Companion.toHttpUrl

internal data class CatalogFont(val id:String,val name:String,val category:String,val filename:String,val bytes:Long,val preview:Int,val sample:String){
 val downloadUrl:String get()="https://raw.githubusercontent.com/google/fonts/main/ofl/".toHttpUrl().newBuilder().addPathSegment(id).addPathSegment(filename).build().toString().replace("[","%5B").replace("]","%5D")
 val licenseAsset:String get()="licenses/font-catalog/$id.txt"
 val supportsChinese:Boolean get()=category=="中文" || category=="东亚" || (category=="手写" && id!="caveat")
}

/** Offline catalog and real raster specimens. Font binaries are downloaded only on request. */
internal object FontCatalog {
 val entries=listOf(
  CatalogFont("notosanssc","思源黑体 · 简体","中文","NotoSansSC[wght].ttf",17772300L,R.drawable.font_preview_notosanssc,"山水天地 日月星辰"),
  CatalogFont("notoserifsc","思源宋体 · 简体","中文","NotoSerifSC[wght].ttf",25125512L,R.drawable.font_preview_notoserifsc,"山水天地 日月星辰"),
  CatalogFont("zcoolkuaile","站酷快乐体","手写","ZCOOLKuaiLe-Regular.ttf",1514968L,R.drawable.font_preview_zcoolkuaile,"山水天地 日月星辰"),
  CatalogFont("zcoolxiaowei","站酷小薇体","中文","ZCOOLXiaoWei-Regular.ttf",6313808L,R.drawable.font_preview_zcoolxiaowei,"山水天地 日月星辰"),
  CatalogFont("zcoolqingkehuangyou","站酷庆科黄油体","中文","ZCOOLQingKeHuangYou-Regular.ttf",8328684L,R.drawable.font_preview_zcoolqingkehuangyou,"山水天地 日月星辰"),
  CatalogFont("longcang","龙藏体","手写","LongCang-Regular.ttf",5162508L,R.drawable.font_preview_longcang,"山水天地 日月星辰"),
  CatalogFont("liujianmaocao","刘建毛草","手写","LiuJianMaoCao-Regular.ttf",4951804L,R.drawable.font_preview_liujianmaocao,"山水天地 日月星辰"),
  CatalogFont("mashanzheng","马善政楷书","手写","MaShanZheng-Regular.ttf",5857936L,R.drawable.font_preview_mashanzheng,"山水天地 日月星辰"),
  CatalogFont("zhimangxing","志莽行书","手写","ZhiMangXing-Regular.ttf",4063532L,R.drawable.font_preview_zhimangxing,"山水天地 日月星辰"),
  CatalogFont("notosanstc","思源黑体 · 繁体","中文","NotoSansTC[wght].ttf",11941968L,R.drawable.font_preview_notosanstc,"山水天地 日月星辰"),
  CatalogFont("notoseriftc","思源宋体 · 繁体","中文","NotoSerifTC[wght].ttf",16851596L,R.drawable.font_preview_notoseriftc,"山水天地 日月星辰"),
  CatalogFont("notosanshk","思源黑体 · 香港","中文","NotoSansHK[wght].ttf",11905808L,R.drawable.font_preview_notosanshk,"山水天地 日月星辰"),
  CatalogFont("notoserifhk","思源宋体 · 香港","中文","NotoSerifHK[wght].ttf",16828640L,R.drawable.font_preview_notoserifhk,"山水天地 日月星辰"),
  CatalogFont("notosansjp","Noto Sans · 日文","东亚","NotoSansJP[wght].ttf",9589900L,R.drawable.font_preview_notosansjp,"山水天地 かなの風景"),
  CatalogFont("notoserifjp","Noto Serif · 日文","东亚","NotoSerifJP[wght].ttf",13574352L,R.drawable.font_preview_notoserifjp,"山水天地 かなの風景"),
  CatalogFont("notosanskr","Noto Sans · 韩文","东亚","NotoSansKR[wght].ttf",10414588L,R.drawable.font_preview_notosanskr,"산과 바다 별빛 아래"),
  CatalogFont("notoserifkr","Noto Serif · 韩文","东亚","NotoSerifKR[wght].ttf",23795420L,R.drawable.font_preview_notoserifkr,"산과 바다 별빛 아래"),
  CatalogFont("roboto","Roboto","西文","Roboto[wdth,wght].ttf",488584L,R.drawable.font_preview_roboto,"AndCode · Create & explore"),
  CatalogFont("inter","Inter","西文","Inter[opsz,wght].ttf",876576L,R.drawable.font_preview_inter,"AndCode · Create & explore"),
  CatalogFont("sourcesans3","Source Sans 3","西文","SourceSans3[wght].ttf",646340L,R.drawable.font_preview_sourcesans3,"AndCode · Create & explore"),
  CatalogFont("opensans","Open Sans","西文","OpenSans[wdth,wght].ttf",532636L,R.drawable.font_preview_opensans,"AndCode · Create & explore"),
  CatalogFont("lato","Lato","西文","Lato-Regular.ttf",656568L,R.drawable.font_preview_lato,"AndCode · Create & explore"),
  CatalogFont("nunito","Nunito","西文","Nunito[wght].ttf",276932L,R.drawable.font_preview_nunito,"AndCode · Create & explore"),
  CatalogFont("poppins","Poppins","西文","Poppins-Regular.ttf",160316L,R.drawable.font_preview_poppins,"AndCode · Create & explore"),
  CatalogFont("raleway","Raleway","西文","Raleway[wght].ttf",312352L,R.drawable.font_preview_raleway,"AndCode · Create & explore"),
  CatalogFont("merriweather","Merriweather","西文","Merriweather[opsz,wdth,wght].ttf",4628080L,R.drawable.font_preview_merriweather,"AndCode · Create & explore"),
  CatalogFont("playfairdisplay","Playfair Display","西文","PlayfairDisplay[wght].ttf",300724L,R.drawable.font_preview_playfairdisplay,"AndCode · Create & explore"),
  CatalogFont("firacode","Fira Code","等宽","FiraCode[wght].ttf",260364L,R.drawable.font_preview_firacode,"code() => 0123 { hello }"),
  CatalogFont("ibmplexmono","IBM Plex Mono","等宽","IBMPlexMono-Regular.ttf",135580L,R.drawable.font_preview_ibmplexmono,"code() => 0123 { hello }"),
  CatalogFont("caveat","Caveat","手写","Caveat[wght].ttf",403648L,R.drawable.font_preview_caveat,"AndCode · Create & explore"),
 )
 val categories=listOf("全部","中文","手写","东亚","西文","等宽")
}

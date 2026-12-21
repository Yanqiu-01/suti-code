#!/usr/bin/env python3
"""Generate offline PNG specimens and OFL notices; full fonts stay in build/ only.
Requires requests, Pillow and fonttools. Run from any directory.
"""
from pathlib import Path
from concurrent.futures import ThreadPoolExecutor
from urllib.parse import quote
import json
import requests
from PIL import Image, ImageDraw, ImageFont
from fontTools.ttLib import TTFont

ROOT = Path(__file__).resolve().parent.parent
CACHE = ROOT / 'build/font-catalog-sources'
DRAW = ROOT / 'app/src/main/res/drawable-nodpi'
LICENSES = ROOT / 'app/src/main/assets/licenses/font-catalog'
for directory in (CACHE, DRAW, LICENSES):
    directory.mkdir(parents=True, exist_ok=True)
# id, label, category, official filename
FONTS = [
 ('notosanssc','思源黑体 · 简体','中文','NotoSansSC[wght].ttf'),
 ('notoserifsc','思源宋体 · 简体','中文','NotoSerifSC[wght].ttf'),
 ('zcoolkuaile','站酷快乐体','手写','ZCOOLKuaiLe-Regular.ttf'),
 ('zcoolxiaowei','站酷小薇体','中文','ZCOOLXiaoWei-Regular.ttf'),
 ('zcoolqingkehuangyou','站酷庆科黄油体','中文','ZCOOLQingKeHuangYou-Regular.ttf'),
 ('longcang','龙藏体','手写','LongCang-Regular.ttf'),
 ('liujianmaocao','刘建毛草','手写','LiuJianMaoCao-Regular.ttf'),
 ('mashanzheng','马善政楷书','手写','MaShanZheng-Regular.ttf'),
 ('zhimangxing','志莽行书','手写','ZhiMangXing-Regular.ttf'),
 ('notosanstc','思源黑体 · 繁体','中文','NotoSansTC[wght].ttf'),
 ('notoseriftc','思源宋体 · 繁体','中文','NotoSerifTC[wght].ttf'),
 ('notosanshk','思源黑体 · 香港','中文','NotoSansHK[wght].ttf'),
 ('notoserifhk','思源宋体 · 香港','中文','NotoSerifHK[wght].ttf'),
 ('notosansjp','Noto Sans · 日文','东亚','NotoSansJP[wght].ttf'),
 ('notoserifjp','Noto Serif · 日文','东亚','NotoSerifJP[wght].ttf'),
 ('notosanskr','Noto Sans · 韩文','东亚','NotoSansKR[wght].ttf'),
 ('notoserifkr','Noto Serif · 韩文','东亚','NotoSerifKR[wght].ttf'),
 ('roboto','Roboto','西文','Roboto[wdth,wght].ttf'),
 ('inter','Inter','西文','Inter[opsz,wght].ttf'),
 ('sourcesans3','Source Sans 3','西文','SourceSans3[wght].ttf'),
 ('opensans','Open Sans','西文','OpenSans[wdth,wght].ttf'),
 ('lato','Lato','西文','Lato-Regular.ttf'),
 ('nunito','Nunito','西文','Nunito[wght].ttf'),
 ('poppins','Poppins','西文','Poppins-Regular.ttf'),
 ('raleway','Raleway','西文','Raleway[wght].ttf'),
 ('merriweather','Merriweather','西文','Merriweather[opsz,wdth,wght].ttf'),
 ('playfairdisplay','Playfair Display','西文','PlayfairDisplay[wght].ttf'),
 ('firacode','Fira Code','等宽','FiraCode[wght].ttf'),
 ('ibmplexmono','IBM Plex Mono','等宽','IBMPlexMono-Regular.ttf'),
 ('caveat','Caveat','手写','Caveat[wght].ttf'),
]

def fetch(url, target):
    if not target.exists():
        response = requests.get(url, timeout=120)
        response.raise_for_status()
        target.write_bytes(response.content)
    return target.read_bytes()

def generate(row):
    slug, label, group, filename = row
    base = f'https://raw.githubusercontent.com/google/fonts/main/ofl/{slug}/'
    source = CACHE / (slug + '.ttf')
    data = fetch(base + quote(filename), source)
    assert 0 < len(data) <= 32 * 1024 * 1024
    license_data = fetch(base + 'OFL.txt', LICENSES / (slug + '.txt'))
    assert b'SIL OPEN FONT LICENSE' in license_data
    sample = ('山水天地 日月星辰' if group == '中文' or (group == '手写' and slug != 'caveat')
              else '山水天地 かなの風景' if slug.endswith('jp')
              else '산과 바다 별빛 아래' if slug.endswith('kr')
              else 'code() => 0123 { hello }' if group == '等宽'
              else 'AndCode · Create & explore')
    with TTFont(source) as tt:
        cmap = tt.getBestCmap()
        assert all(ord(c) in cmap for c in sample if not c.isspace()), (slug, sample)
        axes = [min(a.maxValue, max(a.minValue, 400 if a.axisTag == 'wght' else a.defaultValue)) for a in tt['fvar'].axes] if 'fvar' in tt else []
    def regular(size):
        face = ImageFont.truetype(str(source), size)
        if axes:
            face.set_variation_by_axes(axes)
        return face
    font = regular(62)
    if font.getlength(sample) > 884:
        font = regular(int(62 * 884 / font.getlength(sample)))
    image = Image.new('RGBA', (920, 120), (0, 0, 0, 0))
    draw = ImageDraw.Draw(image)
    left, top, right, bottom = draw.textbbox((0, 0), sample, font=font)
    draw.text((8 - left, (120 - (bottom - top)) // 2 - top), sample, font=font, fill=(0, 0, 0, 255))
    image.save(DRAW / f'font_preview_{slug}.png', optimize=True)
    print(slug, len(data), 'bytes', flush=True)
    return dict(id=slug, name=label, category=group, filename=filename, bytes=len(data),
                sample=sample, downloadUrl=base + quote(filename), licenseUrl=base+'OFL.txt')

with ThreadPoolExecutor(max_workers=4) as pool:
    entries = list(pool.map(generate, FONTS))
(ROOT / 'app/src/main/assets/licenses/font-catalog.json').write_text(json.dumps(entries, ensure_ascii=False, indent=2)+'\n')
q = lambda value: json.dumps(value, ensure_ascii=False)
lines = [f'  CatalogFont({q(e["id"])},{q(e["name"])},{q(e["category"])},{q(e["filename"])},{e["bytes"]}L,R.drawable.font_preview_{e["id"]},{q(e["sample"])}),' for e in entries]
(ROOT / 'app/src/main/java/dev/andcode/workbench/FontCatalog.kt').write_text('''package dev.andcode.workbench

import okhttp3.HttpUrl.Companion.toHttpUrl

internal data class CatalogFont(val id:String,val name:String,val category:String,val filename:String,val bytes:Long,val preview:Int,val sample:String){
 val downloadUrl:String get()="https://raw.githubusercontent.com/google/fonts/main/ofl/".toHttpUrl().newBuilder().addPathSegment(id).addPathSegment(filename).build().toString().replace("[","%5B").replace("]","%5D")
 val licenseAsset:String get()="licenses/font-catalog/$id.txt"
 val supportsChinese:Boolean get()=category=="中文" || category=="东亚" || (category=="手写" && id!="caveat")
}

/** Offline catalog and real raster specimens. Font binaries are downloaded only on request. */
internal object FontCatalog {
 val entries=listOf(
'''+ '\n'.join(lines) + '''
 )
 val categories=listOf("全部","中文","手写","东亚","西文","等宽")
}
''')
print('Generated',len(entries),'real font specimens; no font binaries in app sources.')

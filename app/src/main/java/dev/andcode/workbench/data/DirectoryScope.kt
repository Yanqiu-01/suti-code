package dev.andcode.workbench.data

import java.io.File
import java.nio.file.Files

/** A browse-only conversation has a private anchor for its history, never a writable work directory. */
internal object DirectoryScope {
 const val HOME_ID="andcode-home"
 fun isHome(p:Rows.Project)=p.id==HOME_ID
 const val BROWSE_PREFIX="browse-"
 fun selected(p:Rows.Project)=!p.id.startsWith(BROWSE_PREFIX) || p.originUri.isNotBlank()
 fun requireSelected(p:Rows.Project){require(selected(p)){"请先指定工作目录"}}
 fun privateRoot(managed:File,p:Rows.Project,allowMissing:Boolean=false):File {
  val base=managed.canonicalFile.toPath();val file=File(p.rootPath);val path=file.absoluteFile.toPath().normalize()
  require(path.startsWith(base) && path!=base && path==file.canonicalFile.toPath() && (file.isDirectory || allowMissing&&!file.exists())){"工作目录必须是 AndCode 已导入的项目副本"}
  var cur=base;for(part in base.relativize(path)){cur=cur.resolve(part);require(!Files.isSymbolicLink(cur)){"工作目录不能是符号链接"}}
  return path.toFile()
 }
}

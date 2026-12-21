package dev.andcode.core

import java.io.InputStream

data class WorkspaceNode(val name:String,val directory:Boolean)
data class WorkspaceEntry(val path:String,val directory:Boolean)
data class WorkspaceDirectory(val entries:List<WorkspaceEntry>,val traversal:WorkspaceTraversal)

/** Optional read-through source. Writes always land in Workspace.root. */
interface WorkspaceSource {
 fun entries(directory:String):List<WorkspaceNode>?
 fun open(path:String):InputStream?
}

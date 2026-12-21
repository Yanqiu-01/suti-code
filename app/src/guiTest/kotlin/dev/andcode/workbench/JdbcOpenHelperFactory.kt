package dev.andcode.workbench

import android.database.Cursor
import android.database.MatrixCursor
import androidx.sqlite.db.*
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Test-only bridge: real generated Room DAOs/transactions on host SQLite without Robolectric's x86-only legacy JNI. */
internal class JdbcOpenHelperFactory(private val fieldSize:((Int)->Unit)?=null):SupportSQLiteOpenHelper.Factory {
 override fun create(configuration:SupportSQLiteOpenHelper.Configuration):SupportSQLiteOpenHelper = object:SupportSQLiteOpenHelper {
  private var opened:SupportSQLiteDatabase?=null
  override val databaseName:String? get()=configuration.name
  override fun setWriteAheadLoggingEnabled(enabled:Boolean){}
  @Synchronized private fun open():SupportSQLiteDatabase {
   opened?.let{return it}
   Class.forName("org.sqlite.JDBC")
   val file=configuration.name?.let{configuration.context.getDatabasePath(it).also{p->p.parentFile?.mkdirs()}.absolutePath}?:":memory:"
   val sql=DriverManager.getConnection("jdbc:sqlite:$file")
   val bridge=JdbcDatabase(sql,file,fieldSize)
   val db=bridge.proxy
   configuration.callback.onConfigure(db)
   val version=db.version
   if(version!=configuration.callback.version){
    db.beginTransaction()
    try{if(version==0)configuration.callback.onCreate(db) else if(version<configuration.callback.version)configuration.callback.onUpgrade(db,version,configuration.callback.version) else configuration.callback.onDowngrade(db,version,configuration.callback.version);db.version=configuration.callback.version;db.setTransactionSuccessful()}finally{db.endTransaction()}
   }
   configuration.callback.onOpen(db)
   opened=db;return db
  }
  override val writableDatabase get()=open()
  override val readableDatabase get()=open()
  override fun close(){opened?.close();opened=null}
 }
 private class JdbcDatabase(val connection:Connection,val path:String,val fieldSize:((Int)->Unit)?) {
  private val lock=ReentrantLock(true)
  private val transactions=ArrayList<Boolean>()
  private var rollbackOnly=false
  val proxy:SupportSQLiteDatabase=Proxy.newProxyInstance(SupportSQLiteDatabase::class.java.classLoader,arrayOf(SupportSQLiteDatabase::class.java)){_,method,args->
   val a=args?:emptyArray()
   when(method.name){
    "toString"->"JDBC SQLite ($path)"
    "beginTransaction","beginTransactionNonExclusive","beginTransactionReadOnly"->{begin();Unit}
    "endTransaction"->{end();Unit}
    "setTransactionSuccessful"->{check(lock.isHeldByCurrentThread&&transactions.isNotEmpty());transactions[transactions.lastIndex]=true;Unit}
    "inTransaction","isDbLockedByCurrentThread"->lock.isHeldByCurrentThread&&transactions.isNotEmpty()
    "query"->{val first=a[0];if(first is SupportSQLiteQuery)query(first.sql,bind(first)) else query(first as String,if(a.size>1)a[1] as? Array<*> else null)}
    "compileStatement"->statement(a[0] as String)
    "execSQL","execPerConnectionSQL"->{execute(a[0] as String,if(a.size>1)a[1] as? Array<*> else null);Unit}
    "getVersion"->scalar("PRAGMA user_version").toInt()
    "setVersion"->{execute("PRAGMA user_version=${a[0]}");Unit}
    "getPath"->path
    "isOpen"->!connection.isClosed
    "isReadOnly"->false
    "isWriteAheadLoggingEnabled"->false
    "enableWriteAheadLogging","isExecPerConnectionSQLSupported","yieldIfContendedSafely"->false
    "disableWriteAheadLogging","setLocale","setMaxSqlCacheSize"->Unit
    "setForeignKeyConstraintsEnabled"->{execute("PRAGMA foreign_keys=${if(a[0] as Boolean)1 else 0}");Unit}
    "isDatabaseIntegrityOk"->true
    "getAttachedDbs"->listOf(android.util.Pair("main",path))
    "needUpgrade"->scalar("PRAGMA user_version").toInt()<(a[0] as Int)
    "close"->{lock.withLock{connection.close()};Unit}
    else->error("Host SQLite bridge needs ${method.name}")
   }
  } as SupportSQLiteDatabase
  private fun begin(){lock.lock();try{if(transactions.isEmpty()){connection.autoCommit=false;rollbackOnly=false};transactions+=false}catch(e:Throwable){lock.unlock();throw e}}
  private fun end(){check(lock.isHeldByCurrentThread&&transactions.isNotEmpty());try{if(!transactions.removeAt(transactions.lastIndex))rollbackOnly=true;if(transactions.isEmpty()){if(rollbackOnly)connection.rollback() else connection.commit();connection.autoCommit=true}}finally{lock.unlock()}}
  private fun bind(query:SupportSQLiteQuery):Array<Any?> {
   val args=HashMap<Int,Any?>()
   val program=Proxy.newProxyInstance(SupportSQLiteProgram::class.java.classLoader,arrayOf(SupportSQLiteProgram::class.java)){_,m,a->
    when(m.name){"bindNull"->args[a!![0] as Int]=null;"bindLong","bindDouble","bindString","bindBlob"->args[a!![0] as Int]=a[1];"clearBindings"->args.clear();"close"->Unit;else->error(m.name)}
    null
   } as SupportSQLiteProgram
   query.bindTo(program);return Array(args.keys.maxOrNull()?:0){args[it+1]}
  }
  private fun prepared(sql:String,args:Array<*>?):PreparedStatement=connection.prepareStatement(sql).also{s->
   val count=s.parameterMetaData.parameterCount
   check(args==null||args.size<=count){"bind mismatch: SQL=$sql; supplied=${args?.size}; expected=$count"}
   args?.forEachIndexed{i,v->s.setObject(i+1,v)}
  }
  private fun execute(sql:String,args:Array<*>?=null)=lock.withLock{prepared(sql,args).use{it.execute()}}
  private fun scalar(sql:String):Long=lock.withLock{connection.createStatement().use{s->s.executeQuery(sql).use{r->check(r.next());r.getLong(1)}}}
  private fun query(sql:String,args:Array<*>?):Cursor=lock.withLock {
   prepared(sql,args).use{s->
    if(!s.execute())MatrixCursor(emptyArray()) else s.resultSet.use{r->
     val meta=r.metaData;val cursor=MatrixCursor((1..meta.columnCount).map{meta.getColumnLabel(it)}.toTypedArray())
     while(r.next()){
      val values=(1..meta.columnCount).map{r.getObject(it)}.toTypedArray()
      if(fieldSize!=null)for(value in values)when(value){
       is String->fieldSize(value.toByteArray().size)
       is ByteArray->fieldSize(value.size)
      }
      cursor.addRow(values)
     }
     cursor
    }
   }
  }
  private fun statement(sql:String):SupportSQLiteStatement {
   val values=HashMap<Int,Any?>()
   fun args()=if(values.isEmpty())null else Array((values.keys.maxOrNull()?:0)){values[it+1]}
   return Proxy.newProxyInstance(SupportSQLiteStatement::class.java.classLoader,arrayOf(SupportSQLiteStatement::class.java)){_,m,a->
    when(m.name){
     "bindNull"->{values[a!![0] as Int]=null;Unit}
     "bindLong","bindDouble","bindString","bindBlob"->{values[a!![0] as Int]=a[1];Unit}
     "clearBindings"->{values.clear();Unit}
     "close"->Unit
     "execute"->{execute(sql,args());Unit}
     "executeUpdateDelete"->lock.withLock{prepared(sql,args()).use{it.executeUpdate()}}
     "executeInsert"->lock.withLock{prepared(sql,args()).use{it.executeUpdate()};scalar("SELECT last_insert_rowid()")}
     "simpleQueryForLong"->lock.withLock{prepared(sql,args()).use{s->s.executeQuery().use{r->check(r.next());r.getLong(1)}}}
     "simpleQueryForString"->lock.withLock{prepared(sql,args()).use{s->s.executeQuery().use{r->check(r.next());r.getString(1)}}}
     else->error("Host statement needs ${m.name}")
    }
   } as SupportSQLiteStatement
  }
 }
}

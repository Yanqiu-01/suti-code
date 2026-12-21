package dev.andcode.workbench

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.room.Room
import dev.andcode.core.*
import dev.andcode.workbench.data.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,qualifiers="zh-rCN-w393dp-h810dp")
@ConscryptMode(ConscryptMode.Mode.OFF)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@LooperMode(LooperMode.Mode.PAUSED)
class ProfileImportGuiTest {
 @get:Rule val ui=createComposeRule()
 private val data=ProviderImport.parse("""[{"name":"known","url":"https://one.example/v1","apiKey":"fixture-one","models":["m1","m2"],"protocol":"responses"},{"name":"new","url":"https://two.example/v1","apiKey":"fixture-two","model":"mini"},{"enabled":false,"url":"https://three.example","key":"k"}]""")
 private fun original()=Rows.Profile().apply{id="old";name="Old";baseUrl="https://one.example/v1/";model="m2";modelsJson="[\"m2\",\"m1\"]";protocol="RESPONSES";encryptedKey="unchanged"}
 @Test fun previewSkipsKnownAndAllowsChangingProtocol(){
  var saved=listOf<ProfileChoice>()
  val existing=listOf(original())
  ui.setContent{MaterialTheme{ImportPreview(data,existing,false){saved=it}}}
  ui.onNodeWithTag("api-choice-0").assertIsOff();ui.onNodeWithTag("api-choice-1").assertIsOn()
  ui.onNodeWithText("fixture-two",substring=true).assertDoesNotExist()
  ui.onNodeWithText("Chat Completions（默认） · 切换").performScrollTo().performClick()
  ui.onNodeWithText("确认导入（1）").performClick()
  ui.runOnIdle{assertEquals("new",saved.single().profile.name);assertEquals(Protocol.RESPONSES,saved.single().profile.protocol)}
 }
 @Test fun batchInsertKeepsExistingAndRepeatIsIdempotent(){
  val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),WorkbenchDatabase::class.java).openHelperFactory(JdbcOpenHelperFactory()).allowMainThreadQueries().build()
  try{
   db.store().putProfile(original())
   val choices=data.profiles.map{ProfileChoice(it)}
   assertEquals(1,db.insertProfiles(choices){id,key->assertEquals("fixture-two",key);"cipher:$id"})
   assertEquals(0,db.insertProfiles(choices){_,_->error("should not encrypt duplicate")})
   assertEquals("unchanged",db.store().profile("old").encryptedKey)
   val inserted=db.store().profiles().single{it.id!="old"}
   assertEquals("cipher:"+inserted.id,inserted.encryptedKey);assertEquals("mini",inserted.model)
   assertEquals(1,db.insertProfiles(listOf(ProfileChoice(choices.first().profile,true))){_,_->"extra"})
   assertEquals(3,db.store().profiles().size)
  }finally{db.close()}
 }
 @Test fun encryptionFailureRollsBackBatch(){
  val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),WorkbenchDatabase::class.java).openHelperFactory(JdbcOpenHelperFactory()).allowMainThreadQueries().build()
  try{
   var calls=0
   val failure=runCatching{db.insertProfiles(data.profiles.map{ProfileChoice(it)}){_,_->if(++calls==2)error("fixture failure") else "cipher"}}.exceptionOrNull()
   assertEquals(2,calls);assertNotNull(failure);assertTrue(db.store().profiles().isEmpty())
  }finally{db.close()}
 }
}

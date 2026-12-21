package dev.andcode.workbench

import org.junit.Assert.*
import org.junit.Test
import dev.andcode.core.*

class UiStateTest {
 @Test fun editorDetectsNewAndModifiedBuffers(){assertFalse(WorkbenchUi().editorDirty);assertFalse(WorkbenchUi(editorPath="f",editorText="a",editorBaseline="a").editorDirty);assertTrue(WorkbenchUi(editorPath="f",editorText="b",editorBaseline="a").editorDirty);assertTrue(WorkbenchUi(editorPath="new",editorText="",editorBaseline=null).editorDirty)}
 @Test fun pagedPreviewsNeverEnableSave(){assertFalse(WorkbenchUi(editorPath="huge",editorText="1: sample",editorBaseline=null,editorPaged=true).editorDirty)}
 @Test fun conversationDefaultsPreserveContinuity(){val s=WorkbenchUi();assertFalse(s.freshConversation);assertTrue(s.contextPolicy.autoCompact);assertEquals(80,s.contextPolicy.thresholdPercent)}
 @Test fun actionableApiErrorsHaveDistinctLabels(){assertEquals("鉴权失败",failureLabel(ApiFailure(FailureKind.AUTH,"401")));assertEquals("模型不可用",failureLabel(ApiFailure(FailureKind.MODEL,"model")));assertEquals("地址错误",failureLabel(ApiFailure(FailureKind.ADDRESS,"bad")));assertEquals("协议不兼容",failureLabel(ApiFailure(FailureKind.PROTOCOL,"422")))}
 @Test fun taskAndPatchStatesAreLocalized(){assertEquals("待审查",stateLabel("WAITING_APPROVAL"));assertEquals("已停止",stateLabel("CANCELLED"));assertEquals("已撤销",stateLabel("UNDONE"))}
}

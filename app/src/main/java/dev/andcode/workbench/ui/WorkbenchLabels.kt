package dev.andcode.workbench

import dev.andcode.core.*

fun failureLabel(t: Throwable): String =
  when ((generateSequence(t) { it.cause }.firstOrNull { it is ApiFailure } as? ApiFailure)?.kind) {
    FailureKind.ADDRESS -> "地址错误"
    FailureKind.AUTH -> "鉴权失败"
    FailureKind.MODEL -> "模型不可用"
    FailureKind.PROTOCOL -> "协议不兼容"
    FailureKind.RATE_LIMIT -> "请求受限"
    else -> "连接失败"
  }

fun stateLabel(state: String): String =
  when (state) {
    "RUNNING" -> "运行中"
    "QUEUED" -> "排队中"
    "TIMED_OUT" -> "已超时"
    "DENIED" -> "已拒绝"
    "WAITING_APPROVAL",
    "PENDING" -> "待审查"
    "COMPLETED" -> "已完成"
    "FAILED" -> "失败"
    "CANCELLED" -> "已停止"
    "INTERRUPTED" -> "已中断"
    "APPLIED" -> "已应用"
    "REJECTED" -> "已拒绝"
    "UNDONE" -> "已撤销"
    "APPLYING" -> "应用中"
    "UNDOING" -> "撤销中"
    else -> state
  }

package com.skyphone.overlay.ui

enum class Account { MISSING, EXPIRED, IDENTITY, READY }

enum class Step(val title: String, val action: String) {
    ACCOUNT("登录你的账号", "使用 ChatGPT 登录"),
    EXPIRED("登录已失效", "使用 ChatGPT 登录"),
    IDENTITY("实时会话暂不可用", "查看账号"),
    OVERLAY("允许显示悬浮球", "前往授权"),
    ACCESS("开启操作助手", "开启无障碍服务"),
    READY("一切就绪", "显示悬浮球"),
    FLOATING("悬浮球已开启", "输入指令"),
    CONNECTING("正在连接…", "取消连接"),
    LIVE("会话已连接", "停止会话"),
    RUNNING("正在执行", "停止会话"),
    RETRY("连接中断", "重新连接"),
    CANCELLED("已取消共享", "重新共享屏幕"),
}

fun nextStep(status: SessionStatus, account: Account, overlay: Boolean, access: Boolean,
             floating: Boolean, cancelled: Boolean): Step = when {
    status == SessionStatus.CONNECTING -> Step.CONNECTING
    status == SessionStatus.EXECUTING -> Step.RUNNING
    status == SessionStatus.CONNECTED -> Step.LIVE
    account == Account.MISSING -> Step.ACCOUNT
    account == Account.EXPIRED -> Step.EXPIRED
    account == Account.IDENTITY -> Step.IDENTITY
    !overlay -> Step.OVERLAY
    !access -> Step.ACCESS
    cancelled -> Step.CANCELLED
    status == SessionStatus.ERROR -> Step.RETRY
    floating -> Step.FLOATING
    else -> Step.READY
}

val SessionStatus.active get() = this == SessionStatus.CONNECTED ||
    this == SessionStatus.CONNECTING || this == SessionStatus.EXECUTING

package com.skyphone.overlay.ui

enum class Account { MISSING, EXPIRED, IDENTITY, READY }

enum class SessionStatus(val label: String) {
    DISCONNECTED("未连接"), CONNECTING("连接中"), CONNECTED("聆听中"),
    EXECUTING("执行中"), ERROR("已中断"),
}

enum class Step(val title: String, val action: String) {
    ACCOUNT("登录你的账号", "使用 ChatGPT 登录"),
    EXPIRED("登录已失效", "使用 ChatGPT 登录"),
    IDENTITY("实时会话暂不可用", "查看账号"),
    ACCESS("开启操作助手", "开启无障碍服务"),
    MIC("允许使用麦克风", "授权麦克风"),
    READY("随时开口", "开启语音控制"),
    CONNECTING("正在连接…", "取消连接"),
    LIVE("可以说话了", "停止会话"),
    RUNNING("正在执行", "停止会话"),
    MUTED("麦克风已静音", "停止会话"),
    RETRY("会话中断", "重新连接"),
    CANCELLED("已取消共享", "重新共享屏幕"),
}

fun nextStep(status: SessionStatus, account: Account, microphone: Boolean, access: Boolean,
             muted: Boolean, cancelled: Boolean): Step = when {
    status == SessionStatus.CONNECTING -> Step.CONNECTING
    status.active && muted -> Step.MUTED
    status == SessionStatus.EXECUTING -> Step.RUNNING
    status == SessionStatus.CONNECTED -> Step.LIVE
    account == Account.MISSING -> Step.ACCOUNT
    account == Account.EXPIRED -> Step.EXPIRED
    account == Account.IDENTITY -> Step.IDENTITY
    !microphone -> Step.MIC
    !access -> Step.ACCESS
    cancelled -> Step.CANCELLED
    status == SessionStatus.ERROR -> Step.RETRY
    else -> Step.READY
}

val SessionStatus.active get() = this == SessionStatus.CONNECTED ||
    this == SessionStatus.CONNECTING || this == SessionStatus.EXECUTING

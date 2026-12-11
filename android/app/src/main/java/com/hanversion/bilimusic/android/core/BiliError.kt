package com.hanversion.bilimusic.android.core

/** 与 Apple 端 `BiliError` 保持相同的错误分类与提示文案。 */
sealed class BiliError(message: String) : Exception(message) {
    class Api(val code: Int, val apiMessage: String, val path: String) :
        BiliError("B站接口错误 [$code]：$apiMessage（$path）")

    class Transport(message: String) : BiliError("网络请求失败：$message")

    data object NotLoggedIn : BiliError("需要先登录 Bilibili")

    class Decode(message: String) : BiliError("数据解析失败：$message")

    class Unsupported(message: String) : BiliError(message)
}

/** 取出用于展示的错误文案。 */
fun Throwable.userMessage(): String = when (this) {
    is BiliError -> message ?: "未知错误"
    else -> message ?: this::class.java.simpleName
}

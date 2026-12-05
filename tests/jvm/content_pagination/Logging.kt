package com.example.vkweb.diag

enum class LogTag { SCREEN }
object AppLog {
    fun d(tag: LogTag, text: String, field: Pair<String, Any>) {}
    fun w(tag: LogTag, text: String, field: Pair<String, Any>) {}
}
object FlowLog {
    fun <T, K> merged(name: String, kind: String, before: List<T>, after: List<T>, key: (T) -> K) {}
}

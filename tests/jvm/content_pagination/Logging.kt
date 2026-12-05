package com.example.vkweb.paginationfixture

enum class LogTag { SCREEN, STORE }
object AppLog {
    fun d(tag: LogTag, text: String, vararg fields: Pair<String, Any?>) {}
    fun i(tag: LogTag, text: String, vararg fields: Pair<String, Any?>) {}
    fun w(tag: LogTag, text: String, vararg fields: Pair<String, Any?>) {}
}
object FlowLog {
    fun <T, K> merged(name: String, kind: String, before: List<T>, after: List<T>, key: (T) -> K) {}
}

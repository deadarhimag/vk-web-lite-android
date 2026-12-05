package com.example.vkweb.paginationfixture

object Background {
    fun serial(name: String) = java.util.concurrent.Executor { it.run() }
}

object Looper {
    fun getMainLooper() = this
}

class Handler(looper: Looper) {
    fun post(action: () -> Unit) = action()
}

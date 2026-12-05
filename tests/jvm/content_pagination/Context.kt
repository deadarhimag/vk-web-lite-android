package com.example.vkweb.paginationfixture

import java.io.File

class Context(val filesDir: File = File(".")) {
    val applicationContext get() = this
    fun getString(id: Int): String = id.toString()
}

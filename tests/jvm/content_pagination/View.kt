package com.example.vkweb.paginationfixture


class View(val context: Context = Context()) {
    val list = RecyclerView(context)
    val top = 0
    @Suppress("UNCHECKED_CAST")
    fun <T> findViewById(id: Int): T = list as T

    companion object {
        const val VISIBLE = 0
        const val GONE = 8
    }
}

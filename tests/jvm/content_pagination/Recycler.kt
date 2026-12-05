package androidx.recyclerview.widget

import android.content.Context
import android.view.View

open class ListAdapter<T, V> {
    var currentList: List<T> = emptyList()
        private set
    val itemCount: Int get() = currentList.size
    fun submitList(items: List<T>?, committed: (() -> Unit)? = null) {
        currentList = items.orEmpty()
        committed?.invoke()
    }
}

class LinearLayoutManager(context: Context) {
    var first = -1
    var last = -1
    fun findFirstVisibleItemPosition() = first
    fun findLastVisibleItemPosition() = last
    fun findViewByPosition(position: Int): View? = null
    fun scrollToPosition(position: Int) { first = position }
    fun scrollToPositionWithOffset(position: Int, offset: Int) { first = position }
}

class SimpleItemAnimator(var supportsChangeAnimations: Boolean = true)

class RecyclerView(val context: Context = Context()) {
    companion object {
        const val NO_POSITION = -1
        const val SCROLL_STATE_IDLE = 0
    }
    open class OnScrollListener {
        open fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {}
        open fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {}
    }
    var visibility = 0
    var layoutManager: LinearLayoutManager? = null
    var adapter: ListAdapter<*, *>? = null
    var itemAnimator: Any? = SimpleItemAnimator()
    val paddingTop = 0
    private val listeners = mutableListOf<OnScrollListener>()
    private val delayed = mutableSetOf<Runnable>()

    fun addOnScrollListener(listener: OnScrollListener) { listeners += listener }
    fun removeCallbacks(task: Runnable) { delayed.remove(task) }
    fun postDelayed(task: Runnable, time: Long) { delayed.add(task) }
    fun post(task: Runnable) = task.run()
    fun scrollToEnd() {
        layoutManager!!.last = adapter!!.itemCount - 1
        listeners.forEach { it.onScrolled(this, 0, 1) }
    }
    fun expireTimers() {
        val tasks = delayed.toList()
        delayed.clear()
        tasks.forEach { it.run() }
    }
}

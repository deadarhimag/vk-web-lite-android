package com.example.vkweb.paginationfixture


import com.example.vkweb.owner.OwnerActions
import com.example.vkweb.owner.OwnerRow

class OwnerAdapter(actions: OwnerActions, val onRetry: () -> Unit = {}) : ListAdapter<OwnerRow, Unit>() {
    var ownerId = 0L
    fun reset() {}
}

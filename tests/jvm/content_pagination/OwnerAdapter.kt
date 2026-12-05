package com.example.vkweb.owner

import androidx.recyclerview.widget.ListAdapter

class OwnerAdapter(actions: OwnerActions, val onRetry: () -> Unit = {}) : ListAdapter<OwnerRow, Unit>() {
    var ownerId = 0L
    fun reset() {}
}

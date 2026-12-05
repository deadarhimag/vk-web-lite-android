package com.example.vkweb.ui

import android.view.View

interface OverlayPanel {
    val frame: PanelFrame
    val isShown: Boolean
    val hasData: Boolean
    val isShowingSaved: Boolean
    fun hide()
    fun clear()
    fun setBanner(text: Int?)
}

class PanelFrame(root: View) {
    var isShown = false
        private set
    fun show() { isShown = true }
    fun hide() { isShown = false }
    fun showLoading() {}
    fun showNothingSaved() {}
    fun showContent() {}
    fun setBanner(text: Int?) {}
}

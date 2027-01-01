package com.directvc.ui.screens

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.widget.FrameLayout

/** Holds the settings sheet. While it closes it is only a picture: touches reach the screen behind it. */
class SheetBackdrop(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {
    var isClosing = false

    override fun dispatchTouchEvent(event: MotionEvent): Boolean = !isClosing && super.dispatchTouchEvent(event)
}

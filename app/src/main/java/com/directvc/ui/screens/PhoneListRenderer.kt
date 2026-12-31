package com.directvc.ui.screens

import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import com.directvc.R
import com.directvc.ui.*

internal class PhoneListRenderer(private val views: ScreenViews, private val dispatch: (UiAction) -> Unit) {
    fun render(model: ScreenModel) {
        val phones = (model.state as UiState.PhoneList).phones
        views.pbConnecting.visibility = View.GONE
        views.tvWaitingText.text = views.string(R.string.phones)
        views.tvWaitingSubtext.text = views.string(R.string.phones_detail)
        val list = views.phoneList
        // The same phones keep their rows, so a changed dot does not make the list flash.
        if ((0 until list.childCount).map { list.getChildAt(it).tag } != phones.map { it.key }) {
            list.removeAllViews()
            for (phone in phones) {
                LayoutInflater.from(list.context).inflate(R.layout.row_phone, list, false).also { list.addView(it) }.apply {
                    tag = phone.key
                    setOnClickListener { dispatch(UiAction.OpenPhone(phone.key)) }
                }
            }
        }
        phones.forEachIndexed { index, phone ->
            val (dot, spoken) = when (phone.status) {
                PhoneStatus.READY -> R.drawable.bg_dot_green to R.string.phone_ready
                PhoneStatus.BUSY -> R.drawable.bg_dot_amber to R.string.phone_busy
                PhoneStatus.OFFLINE -> R.drawable.bg_dot_red to R.string.phone_offline
                PhoneStatus.WAITING -> R.drawable.bg_dot_grey to R.string.phone_waiting
            }
            list.getChildAt(index).apply {
                contentDescription = views.string(spoken, phone.name)
                findViewById<TextView>(R.id.tv_row_phone_name).text = phone.name
                findViewById<View>(R.id.view_row_phone_dot).setBackgroundResource(dot)
            }
        }
    }
}

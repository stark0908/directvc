package com.directvc.ui.screens

import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import com.directvc.R
import com.directvc.ui.*

internal class PhoneListRenderer(private val views: ScreenViews, private val dispatch: (UiAction) -> Unit) {
    fun render(model: ScreenModel) {
        val state = model.state as UiState.PhoneList
        val phones = state.phones
        views.pbConnecting.visibility = View.GONE
        views.tvWaitingText.text = views.string(R.string.phones)
        views.tvWaitingSubtext.text = if (state.serverLost) views.string(R.string.server_unreachable_retrying_in_1_ss)
            else views.string(R.string.phones_detail)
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
            val (dot, spoken, shown) = when (phone.status) {
                PhoneStatus.READY -> Triple(R.drawable.bg_dot_green, R.string.phone_ready, R.string.status_ready)
                PhoneStatus.BUSY -> Triple(R.drawable.bg_dot_amber, R.string.phone_busy, R.string.on_another_call)
                PhoneStatus.OFFLINE -> Triple(R.drawable.bg_dot_red, R.string.phone_offline, R.string.status_not_available)
                PhoneStatus.WAITING -> Triple(R.drawable.bg_dot_grey, R.string.phone_waiting, R.string.awaiting_server_approval)
            }
            list.getChildAt(index).apply {
                contentDescription = views.string(spoken, phone.name)
                findViewById<TextView>(R.id.tv_row_phone_name).text = phone.name
                findViewById<TextView>(R.id.tv_row_phone_status).text = views.string(shown)
                findViewById<View>(R.id.view_row_phone_dot).setBackgroundResource(dot)
            }
        }
    }
}

package com.directvc.ui.screens

import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import com.directvc.R
import com.directvc.pairing.PeerBook
import com.directvc.ui.*

internal class NamePhoneRenderer(private val views: ScreenViews, private val dispatch: (UiAction) -> Unit) {
    fun render(model: ScreenModel) {
        val state = model.state as UiState.NamePhone
        views.pbConnecting.visibility = View.GONE
        views.tvWaitingText.text = views.string(R.string.name_this_phone)
        views.tvWaitingSubtext.text = views.string(if (state.isEarlier) R.string.name_earlier_detail else R.string.name_this_phone_detail)
        views.pairingContainer.visibility = View.VISIBLE
        val input = views.inputPhoneName
        input.visibility = View.VISIBLE
        if (input.tag != state) { // drawing the same screen again keeps what was typed
            input.tag = state
            input.setText(state.name)
            input.setSelection(0, input.length())
        }
        val save = {
            if (PeerBook.cleanName(input.text.toString()) == null) input.error = views.string(R.string.phone_name)
            else {
                input.context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(input.windowToken, 0)
                dispatch(UiAction.RenamePhone(state.key, input.text.toString()))
            }
        }
        input.setOnEditorActionListener { _, action, _ -> (action == EditorInfo.IME_ACTION_DONE).also { if (it) save() } }
        views.btnStateAction.visibility = View.VISIBLE
        views.btnStateAction.text = views.string(R.string.save_name)
        views.btnStateAction.setOnClickListener { save() }
    }
}

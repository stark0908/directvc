package com.directvc.ui.screens

import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.TextView
import com.directvc.R
import com.directvc.pairing.PeerRecord
import com.directvc.ui.UiAction

/** The phones in the settings sheet. With one phone the sheet looks as it always did, plus "Pair new phone". */
class SettingsPhonesRenderer(private val views: ScreenViews, private val dispatch: (UiAction) -> Unit) {
    fun render(phones: List<PeerRecord>, canManage: Boolean, canPair: Boolean) {
        val several = phones.size > 1
        views.settingsPairedCard.visibility = if (several) View.GONE else View.VISIBLE
        views.settingsPhones.visibility = if (several) View.VISIBLE else View.GONE
        views.settingsPhones.removeAllViews()
        if (several) for (phone in phones) {
            val row = LayoutInflater.from(views.settingsPhones.context).inflate(R.layout.row_settings_phone, views.settingsPhones, false)
            row.findViewById<TextView>(R.id.tv_settings_phone_name).text = phone.name
            row.findViewById<Button>(R.id.btn_settings_phone_rename).apply {
                visibility = if (canManage) View.VISIBLE else View.GONE
                contentDescription = views.string(R.string.rename_named, phone.name)
                setOnClickListener { dispatch(UiAction.EditPhoneName(phone.key)) }
            }
            row.findViewById<Button>(R.id.btn_settings_phone_remove).apply {
                visibility = if (canManage) View.VISIBLE else View.GONE
                contentDescription = views.string(R.string.remove_named, phone.name)
                setOnClickListener { dispatch(UiAction.RemovePhone(phone.key)) }
            }
            views.settingsPhones.addView(row)
        }
        views.btnSheetResetPairing.text = views.string(if (several) R.string.reset_pairing_all else R.string.reset_pairing)
        views.btnSheetPairPhone.visibility = if (canPair) View.VISIBLE else View.GONE
        views.btnSheetPairPhone.setOnClickListener { dispatch(UiAction.StartPairing) }
    }
}

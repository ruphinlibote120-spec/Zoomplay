package com.zoomplay.app

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Construit la page Réglages : des sections, chacune dans un bloc. */
class SettingsUi(private val ctx: Context, private val box: LinearLayout) {
    private var card: LinearLayout? = null
    private fun d(v: Float) = ctx.dp(v).toInt()

    fun section(title: String) {
        val h = TextView(ctx)
        h.text = title
        h.textSize = 13f
        h.setTypeface(null, android.graphics.Typeface.BOLD)
        h.setTextColor(ctx.tc(R.attr.zMuted))
        h.setPadding(d(4f), d(14f), 0, d(6f))
        box.addView(h)
        val c = LinearLayout(ctx)
        c.orientation = LinearLayout.VERTICAL
        c.setBackgroundResource(R.drawable.bg_box)
        c.setPadding(d(14f), d(2f), d(14f), d(2f))
        box.addView(c)
        card = c
    }

    private fun line(icon: Int, title: String, sub: String): LinearLayout {
        val r = LinearLayout(ctx)
        r.gravity = Gravity.CENTER_VERTICAL
        r.minimumHeight = d(58f)
        r.setPadding(0, d(6f), 0, d(6f))
        val img = ImageView(ctx)
        img.setImageResource(icon)
        img.setColorFilter(ctx.tc(R.attr.zAccent))
        r.addView(img, LinearLayout.LayoutParams(d(22f), d(22f)))
        val col = LinearLayout(ctx)
        col.orientation = LinearLayout.VERTICAL
        val t = TextView(ctx)
        t.text = title
        t.textSize = 14.5f
        t.setTextColor(ctx.tc(R.attr.zText))
        col.addView(t)
        val s = TextView(ctx)
        s.text = sub
        s.textSize = 12f
        s.setTextColor(ctx.tc(R.attr.zMuted))
        col.addView(s)
        val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        lp.marginStart = d(14f)
        r.addView(col, lp)
        card?.addView(r)
        return r
    }

    fun row(icon: Int, title: String, sub: String, onClick: () -> Unit) {
        val r = line(icon, title, sub)
        val go = ImageView(ctx)
        go.setImageResource(R.drawable.ic_chevron)
        go.setColorFilter(ctx.tc(R.attr.zMuted))
        r.addView(go, LinearLayout.LayoutParams(d(20f), d(20f)))
        r.isClickable = true
        r.isFocusable = true
        r.setOnClickListener { onClick() }
    }

    fun toggle(icon: Int, title: String, sub: String, on: Boolean, onToggle: () -> Unit) {
        val r = line(icon, title, sub)
        val sw = SwitchCompat(ctx)
        sw.isChecked = on
        sw.contentDescription = title
        sw.isClickable = false
        r.addView(sw)
        r.isClickable = true
        r.isFocusable = true
        r.setOnClickListener { onToggle() }
    }

    fun note(text: String) {
        val t = TextView(ctx)
        t.text = text
        t.textSize = 12f
        t.gravity = Gravity.CENTER
        t.setTextColor(ctx.tc(R.attr.zMuted))
        t.setPadding(0, d(16f), 0, 0)
        box.addView(t)
    }

    fun choose(title: String, names: List<String>, cur: Int, onPick: (Int) -> Unit) {
        MaterialAlertDialogBuilder(ctx, R.style.ZoomDialog)
            .setTitle(title)
            .setSingleChoiceItems(names.toTypedArray(), cur) { dlg, i -> dlg.dismiss(); onPick(i) }
            .show()
    }

    fun checks(title: String, names: List<String>, on: BooleanArray, onChange: (Int, Boolean) -> Unit) {
        MaterialAlertDialogBuilder(ctx, R.style.ZoomDialog)
            .setTitle(title)
            .setMultiChoiceItems(names.toTypedArray(), on) { _, i, v -> onChange(i, v) }
            .setPositiveButton("Fermer", null)
            .show()
    }
}

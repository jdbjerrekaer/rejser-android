package dk.jonatan.rejser

import android.app.Activity
import android.app.AlertDialog
import android.text.InputFilter
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout

fun isOk(code: Int) = code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER

fun Activity.menu(title: String, options: List<Pair<String, () -> Unit>>) {
    AlertDialog.Builder(this).setTitle(title).setItems(options.map { it.first }.toTypedArray()) { _, i -> options[i].second() }.show()
}

/** Asks for a name of her own for a place. OK saves too, not only the button. */
fun Activity.askName(title: String, now: String, named: (String) -> Unit) {
    val input = EditText(this).apply { setText(now); setSingleLine(); filters = arrayOf(InputFilter.LengthFilter(24)) }
    val pad = (20 * resources.displayMetrics.density).toInt()
    val box = FrameLayout(this).apply { setPadding(pad, pad / 2, pad, 0); addView(input) }
    lateinit var dialog: AlertDialog
    fun save() { val n = input.text.trim().toString(); if (n.isNotEmpty()) named(n); dialog.dismiss() }
    dialog = AlertDialog.Builder(this).setTitle(title).setView(box).setPositiveButton("Gem") { _, _ -> save() }.setNegativeButton("Annuller", null).create()
    input.setOnEditorActionListener { _, _, _ -> save(); true }
    input.setOnKeyListener { _, code, e -> if (isOk(code)) { if (e.action == KeyEvent.ACTION_UP) save(); true } else false }
    dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    dialog.show()
    for (b in listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE)) dialog.getButton(b).isAllCaps = false
}

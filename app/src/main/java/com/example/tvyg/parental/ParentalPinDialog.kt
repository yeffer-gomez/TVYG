package com.example.tvyg.parental

import android.content.Context
import android.content.DialogInterface
import android.text.InputFilter
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import com.example.tvyg.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Diálogos del control parental.
 *
 * [verify] pide el PIN y solo continúa si es correcto; [create] pide un PIN
 * nuevo por duplicado. Ambos se quedan abiertos cuando la validación falla, para
 * no obligar a repetir todo con el mando.
 */
object ParentalPinDialog {

    /**
     * Pide el PIN actual. Al entrar en +18 [unlockOnSuccess] desbloquea la sesión;
     * en los ajustes solo autentica, para no abrir el contenido de paso.
     */
    fun verify(
        context: Context,
        parental: ParentalControl,
        onVerified: () -> Unit,
        unlockOnSuccess: Boolean = true
    ) {
        if (!parental.hasPin) return

        show(
            context = context,
            title = context.getString(R.string.parental_title),
            message = context.getString(R.string.parental_enter_pin),
            withConfirmation = false,
            validate = { pin, _, showError ->
                when {
                    !ParentalControl.isValidPin(pin) -> {
                        showError(R.string.parental_error_length)
                        false
                    }
                    !(if (unlockOnSuccess) parental.unlock(pin) else parental.verify(pin)) -> {
                        showError(R.string.parental_error_wrong)
                        false
                    }
                    else -> true
                }
            },
            onAccepted = { onVerified() }
        )
    }

    /**
     * Pide un PIN nuevo. [onCreated] recibe el PIN ya validado; guardarlo (y
     * desbloquear o no) lo decide quien llama.
     */
    fun create(
        context: Context,
        title: String,
        message: String,
        onCreated: (String) -> Unit
    ) {
        show(
            context = context,
            title = title,
            message = message,
            withConfirmation = true,
            validate = { pin, confirmation, showError ->
                when {
                    !ParentalControl.isValidPin(pin) -> {
                        showError(R.string.parental_error_length)
                        false
                    }
                    pin != confirmation -> {
                        showError(R.string.parental_error_mismatch)
                        false
                    }
                    else -> true
                }
            },
            onAccepted = onCreated
        )
    }

    private fun show(
        context: Context,
        title: String,
        message: String,
        withConfirmation: Boolean,
        validate: (pin: String, confirmation: String, showError: (Int) -> Unit) -> Boolean,
        onAccepted: (String) -> Unit
    ) {
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_parental_pin, null)
        val messageView = view.findViewById<TextView>(R.id.parentPinMessage)
        val input = view.findViewById<EditText>(R.id.parentPinInput)
        val confirmation = view.findViewById<EditText>(R.id.parentPinConfirm)
        val errorView = view.findViewById<TextView>(R.id.parentPinError)

        messageView.text = message
        confirmation.visibility = if (withConfirmation) View.VISIBLE else View.GONE

        digitsOnly(input)
        digitsOnly(confirmation)

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setView(view)
            .setPositiveButton(R.string.accept, null)
            .setNegativeButton(R.string.cancel, null)
            .create()

        val submit = {
            val pin = input.text.toString()
            val repeated = if (withConfirmation) confirmation.text.toString() else pin
            val showError: (Int) -> Unit = { messageRes ->
                errorView.setText(messageRes)
                errorView.visibility = View.VISIBLE
            }
            errorView.visibility = View.GONE

            if (validate(pin, repeated, showError)) {
                dialog.dismiss()
                onAccepted(pin)
            }
        }

        dialog.setOnShowListener {
            // No se cierra sola: un PIN corto o incorrecto se corrige aquí mismo.
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener { submit() }

            input.requestFocus()

            val onDone = { _: TextView, actionId: Int, _: KeyEvent? ->
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    if (withConfirmation && input.hasFocus()) {
                        confirmation.requestFocus()
                    } else {
                        submit()
                    }
                    true
                } else {
                    false
                }
            }
            input.setOnEditorActionListener(onDone)
            confirmation.setOnEditorActionListener(onDone)
        }

        dialog.show()
    }

    private fun digitsOnly(field: EditText) {
        field.filters = arrayOf(
            InputFilter.LengthFilter(4),
            InputFilter { source, start, end, _, _, _ ->
                source.subSequence(start, end).filter(Char::isDigit)
            }
        )
    }
}

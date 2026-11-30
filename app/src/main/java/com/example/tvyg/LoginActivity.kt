package com.example.tvyg

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.util.Patterns
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import com.example.tvyg.databinding.ActivityLoginBinding
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException

/**
 * Inicio de sesión con correo y contraseña usando Firebase Authentication.
 *
 * Las cuentas se crean desde la consola de Firebase; aquí solo se entra y, si
 * hace falta, se pide el correo de restablecimiento de contraseña.
 */
class LoginActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLoginBinding

    /**
     * Puede ser null si el proyecto no tiene `google-services.json` o Firebase
     * no llegó a inicializarse: en ese caso la pantalla avisa en vez de caerse.
     */
    private val auth: FirebaseAuth? by lazy {
        runCatching { FirebaseAuth.getInstance() }.getOrNull()
    }

    private var busy = false
    private var navigated = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Aquí conviene que el teclado en pantalla redimensione el formulario
        // (en el resto de la app las barras se ocultan). El modo adjustResize
        // se declara en el manifiesto.
        WindowCompat.setDecorFitsSystemWindows(window, true)

        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupListeners()
        adaptToTelevision()
    }

    /**
     * En TV no hay toque: el foco arranca en el correo para que el mando
     * encuentre el formulario de inmediato, pero el teclado en pantalla no se
     * abre solo. Se abre al pulsar el centro sobre un campo, de modo que el
     * formulario y el botón de entrar se ven completos al llegar.
     */
    private fun adaptToTelevision() {
        if (!isTelevision()) return

        listOf(binding.emailEditText, binding.passwordEditText).forEach { field ->
            field.showSoftInputOnFocus = false
            field.setOnKeyListener { view, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN && keyCode.isCenterKey()) {
                    showKeyboard(view)
                    true
                } else {
                    false
                }
            }
        }

        binding.emailEditText.post { binding.emailEditText.requestFocus() }
    }

    /** Abre el teclado en pantalla a petición del mando. */
    private fun showKeyboard(view: View) {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        imm.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
    }

    /** Teclas de "aceptar" del mando: centro, OK o el botón A de algunos mandos. */
    private fun Int.isCenterKey(): Boolean =
        this == KeyEvent.KEYCODE_DPAD_CENTER ||
            this == KeyEvent.KEYCODE_ENTER ||
            this == KeyEvent.KEYCODE_NUMPAD_ENTER ||
            this == KeyEvent.KEYCODE_BUTTON_A

    private fun setupListeners() {
        binding.submitButton.setOnClickListener { submit() }
        binding.forgotPasswordText.setOnClickListener { sendPasswordReset() }

        binding.showPasswordCheck.setOnCheckedChangeListener { _, visible ->
            togglePasswordVisibility(visible)
        }

        binding.passwordEditText.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                submit()
                true
            } else {
                false
            }
        }
    }

    // ------------------------------------------------------------ Acciones

    private fun submit() {
        if (busy) return

        val email = binding.emailEditText.text.toString().trim()
        val password = binding.passwordEditText.text.toString()

        if (!Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
            binding.emailEditText.requestFocus()
            showError(getString(R.string.login_error_email_format))
            return
        }
        if (password.length < MIN_PASSWORD_LENGTH) {
            binding.passwordEditText.requestFocus()
            showError(getString(R.string.login_error_password))
            return
        }

        val firebase = auth
        if (firebase == null) {
            showError(getString(R.string.login_error_no_firebase))
            return
        }

        hideKeyboard()
        hideMessage()
        setBusy(true)

        val task = firebase.signInWithEmailAndPassword(email, password)

        task.addOnCompleteListener { result ->
            if (isFinishing || isDestroyed) return@addOnCompleteListener
            setBusy(false)

            if (result.isSuccessful) {
                goToMenu(email)
            } else {
                showError(errorMessage(result.exception))
            }
        }
    }

    private fun sendPasswordReset() {
        if (busy) return

        val email = binding.emailEditText.text.toString().trim()
        if (!Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
            binding.emailEditText.requestFocus()
            showError(getString(R.string.login_error_email_format))
            return
        }

        val firebase = auth
        if (firebase == null) {
            showError(getString(R.string.login_error_no_firebase))
            return
        }

        hideKeyboard()
        hideMessage()
        setBusy(true)

        firebase.sendPasswordResetEmail(email).addOnCompleteListener { result ->
            if (isFinishing || isDestroyed) return@addOnCompleteListener
            setBusy(false)

            if (result.isSuccessful) {
                showInfo(getString(R.string.login_reset_sent))
            } else {
                showError(errorMessage(result.exception))
            }
        }
    }

    private fun goToMenu(email: String) {
        if (navigated) return
        navigated = true

        Toast.makeText(this, getString(R.string.login_welcome, email), Toast.LENGTH_SHORT).show()
        startActivity(
            Intent(this, Menu::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            }
        )
        finish()
    }

    // ------------------------------------------------------------- Estado

    /** Bloquea el formulario mientras Firebase responde para evitar dobles envíos. */
    private fun setBusy(value: Boolean) {
        busy = value

        binding.loginProgress.visibility = if (value) View.VISIBLE else View.GONE
        binding.emailEditText.isEnabled = !value
        binding.passwordEditText.isEnabled = !value
        binding.showPasswordCheck.isEnabled = !value
        binding.forgotPasswordText.isEnabled = !value
        binding.submitButton.isEnabled = !value
    }

    private fun showError(text: String) = showMessage(text, isError = true)

    private fun showInfo(text: String) = showMessage(text, isError = false)

    private fun showMessage(text: String, isError: Boolean) {
        binding.messageText.text = text
        binding.messageText.setTextColor(
            ContextCompat.getColor(this, if (isError) R.color.tv_error else R.color.tv_primary)
        )
        binding.messageText.visibility = View.VISIBLE
    }

    private fun hideMessage() {
        binding.messageText.visibility = View.GONE
    }

    /**
     * Firebase devuelve códigos estables; se traducen para no enseñar mensajes
     * en inglés ni detalles internos del SDK.
     */
    private fun errorMessage(error: Exception?): String {
        val code = (error as? FirebaseAuthException)?.errorCode
        return when (code) {
            "ERROR_INVALID_EMAIL" -> getString(R.string.login_error_email_format)
            "ERROR_WRONG_PASSWORD",
            "ERROR_INVALID_CREDENTIAL",
            "ERROR_INVALID_LOGIN_CREDENTIALS" -> getString(R.string.login_error_credentials)
            "ERROR_USER_NOT_FOUND" -> getString(R.string.login_error_user_not_found)
            "ERROR_USER_DISABLED" -> getString(R.string.login_error_user_disabled)
            "ERROR_WEAK_PASSWORD" -> getString(R.string.login_error_password)
            "ERROR_TOO_MANY_REQUESTS" -> getString(R.string.login_error_too_many)
            "ERROR_NETWORK_REQUEST_FAILED" -> getString(R.string.login_error_network)
            "ERROR_OPERATION_NOT_ALLOWED" -> getString(R.string.login_error_not_enabled)
            else -> error?.localizedMessage?.takeIf { it.isNotBlank() }
                ?: getString(R.string.login_error_generic)
        }
    }

    // ------------------------------------------------------------- Teclado

    private fun togglePasswordVisibility(visible: Boolean) {
        val cursor = binding.passwordEditText.selectionEnd.coerceAtLeast(0)
        binding.passwordEditText.inputType =
            if (visible) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            } else {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
        binding.passwordEditText.setSelection(cursor.coerceAtMost(binding.passwordEditText.text.length))
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        imm.hideSoftInputFromWindow(binding.root.windowToken, 0)
    }

    companion object {
        /** Firebase exige un mínimo de 6 caracteres para las contraseñas. */
        private const val MIN_PASSWORD_LENGTH = 6
    }
}

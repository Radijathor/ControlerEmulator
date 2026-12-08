package com.controleremulator.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.controleremulator.hid.ControllerType
import com.controleremulator.hid.HidService
import com.controleremulator.hid.HidTransport
import com.controleremulator.hid.KeyStroke
import com.controleremulator.hid.OutputMode
import com.controleremulator.hid.PadButton
import com.controleremulator.hid.PadConnectionState
import com.controleremulator.hid.PadState
import com.controleremulator.hid.strokeFor
import com.controleremulator.layout.LayoutStore
import com.controleremulator.R
import com.controleremulator.pad.PadSurfaceView

/**
 * The controller itself: a full-screen pad surface wired to the transport.
 *
 * Deliberately thin. The surface knows nothing about Bluetooth and the
 * transport knows nothing about touches; this class is the only thing that
 * knows both, which is what keeps the rejected Wi-Fi transport a bounded
 * addition rather than a rewrite.
 */
class PadActivity : AppCompatActivity() {

    private lateinit var pad: PadSurfaceView
    private lateinit var prefs: Prefs

    private var transport: HidTransport? = null
    private var bound = false

    /**
     * A private copy of the pad's state.
     *
     * The surface hands out its own mutable instance, and mutating that would
     * interfere with its change detection. Copying first also gives a clean
     * place to apply the digital-trigger policy, which the surface does not
     * know about.
     */
    private val outgoing = PadState()

    /** Shown over the pad while keys, not gamepad input, are being sent. */
    private lateinit var modeLabel: TextView

    // Type-to-PC: the faint handle, the bottom bar and its field, and whether the bar is open.
    private lateinit var typeHandle: TextView
    private lateinit var typingBar: LinearLayout
    private lateinit var typingField: EditText
    private lateinit var typingBackCallback: OnBackPressedCallback
    private var typing = false

    /** The field's text as last mirrored to the PC; the diff base for the next change. */
    private var typedMirror = ""

    /** Set while this code edits the field itself (clear, strip), so the watcher ignores it. */
    private var typingGuard = false

    /** Whether this screen is in the foreground; the service may bind after onResume. */
    private var resumed = false

    /**
     * This screen can't start Bluetooth: the Connect screen owns permissions and
     * registration. So when the link has been stopped (the notification's Stop)
     * or Bluetooth is unavailable, a controller here would silently do nothing.
     * Go back to the Connect screen, which says why and can start it again.
     */
    private val linkListener = object : HidTransport.Listener {
        override fun onConnectionStateChanged(state: PadConnectionState, detail: String?) {
            if (state.isDead()) finish()
        }
    }

    private fun PadConnectionState.isDead(): Boolean =
        this == PadConnectionState.IDLE || this == PadConnectionState.BLOCKED ||
            this == PadConnectionState.UNSUPPORTED || this == PadConnectionState.ERROR

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            transport = (service as? HidService.LocalBinder)?.transport
            bound = true
            val t = transport ?: return
            // Reopened after Stop: the link is already gone, so don't wait for a change.
            if (t.connectionState.isDead()) {
                finish()
                return
            }
            t.addListener(linkListener)
            t.setOutput(prefs.outputMode, prefs.keyMap)
            t.setKeepAlive(resumed)
            updateTypeHandle()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            transport?.removeListener(linkListener)
            transport = null
            bound = false
            if (typing) closeTyping()
            updateTypeHandle()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)

        // The surface reads window insets to keep controls clear of cutouts and
        // the gesture bar, which only works if the window is edge to edge.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        pad = PadSurfaceView(this)
        pad.onStateChanged = ::sendState

        // Keyboard mode turns the sticks into on/off keys, which a game reads as
        // buttons. Nothing on this screen used to say so, and it cost a confused
        // session ("the left stick registers as buttons"). Shown only in keyboard
        // mode, since gamepad is the normal case.
        val d = resources.displayMetrics.density
        modeLabel = TextView(this).apply {
            setText(R.string.pad_keyboard_mode_label)
            setTextColor(0xE6FFC107.toInt()) // amber: noticeable, not alarming
            textSize = 13f
            setPadding((12 * d).toInt(), (4 * d).toInt(), (12 * d).toInt(), (4 * d).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 14 * d
                setColor(0x99000000.toInt())
                setStroke((1 * d).toInt(), 0x80FFC107.toInt())
            }
            // Not clickable, so touches fall through to the controls underneath.
            isClickable = false
            isFocusable = false
        }
        // A small, faint handle for switching layouts mid-session. Long-press only, so a stray touch
        // while playing cannot open it; it is a separate view so it only blocks its own area of the pad.
        val handle = TextView(this).apply {
            setText(R.string.pad_layouts_handle)
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 11f
            alpha = 0.6f
            setPadding((14 * d).toInt(), (5 * d).toInt(), (14 * d).toInt(), (5 * d).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 12 * d
                setColor(0x99000000.toInt())
            }
            setOnLongClickListener {
                showLayoutPicker()
                true
            }
        }
        // Same style and long-press rule as the layouts handle; only offered when there is a keyboard to type on.
        typeHandle = TextView(this).apply {
            setText(R.string.pad_type_handle)
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 11f
            alpha = 0.6f
            setPadding((14 * d).toInt(), (5 * d).toInt(), (14 * d).toInt(), (5 * d).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 12 * d
                setColor(0x99000000.toInt())
            }
            visibility = View.GONE
            setOnLongClickListener {
                openTyping()
                true
            }
        }
        val handleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(handle, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            addView(
                typeHandle,
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = (6 * d).toInt() },
            )
        }
        // One column at top centre so the handles and the keyboard-mode label can never overlap.
        val topColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(handleRow, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            addView(
                modeLabel,
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = (4 * d).toInt() },
            )
        }
        val root = FrameLayout(this)
        root.addView(pad, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(
            topColumn,
            FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
                .apply { topMargin = (8 * d).toInt() },
        )
        buildTypingBar(root, d)
        setContentView(root)

        // Back closes the typing bar first; only when it is open, so back behaves as before otherwise.
        typingBackCallback = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() = closeTyping()
        }
        onBackPressedDispatcher.addCallback(this, typingBackCallback)

        goImmersive()
    }

    override fun onStart() {
        super.onStart()
        applyLayoutAndSettings()
        HidService.start(this)
        if (!bound) {
            bindService(Intent(this, HidService::class.java), connection, Context.BIND_AUTO_CREATE)
        }
    }

    override fun onResume() {
        super.onResume()
        // Settings may have changed while this screen was in the background.
        applyLayoutAndSettings()
        transport?.setOutput(prefs.outputMode, prefs.keyMap)
        // Keep the link out of sniff mode only while someone is actually playing.
        resumed = true
        transport?.setKeepAlive(true)
        if (!typing) goImmersive()
    }

    override fun onPause() {
        super.onPause()
        if (typing) closeTyping()
        resumed = false
        transport?.setKeepAlive(false)
        // Nothing may be left held when this screen loses the foreground.
        releaseEverything()
    }

    override fun onStop() {
        super.onStop()
        transport?.removeListener(linkListener)
        if (bound) {
            unbindService(connection)
            bound = false
        }
    }

    /**
     * Fires when the notification shade comes down, among other things. Without
     * this, a button held at that moment stays held — the classic stuck-input
     * bug the design calls out.
     */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // While typing, the bars may show with the IME; closeTyping() re-enters immersive.
        if (hasFocus) { if (!typing) goImmersive() } else releaseEverything()
    }

    // --------------------------------------------------------------- wiring

    private fun applyLayoutAndSettings() {
        val (_, layout) = LayoutAccess.loadActive(this)

        pad.stickRadiusFraction = prefs.stickRadius
        pad.deadzoneOverride = prefs.deadzone
        pad.curveOverride = prefs.curve
        pad.opacityScale = prefs.opacity / Prefs.DEFAULT_OPACITY
        pad.sizeScale = prefs.sizeScale
        pad.hapticsEnabled = prefs.haptics
        pad.layout = layout
        // Xbox mode has no keyboard output, whatever the saved output mode says.
        modeLabel.visibility =
            if (prefs.outputMode == OutputMode.KEYBOARD && prefs.controllerType == ControllerType.CLASSIC) View.VISIBLE
            else View.GONE
        updateTypeHandle()
    }

    /** Typing needs a keyboard on the wire: Generic mode only, never Xbox. */
    private fun updateTypeHandle() {
        val available = transport?.supportsTyping == true
        typeHandle.visibility = if (available) View.VISIBLE else View.GONE
        if (!available && typing) closeTyping()
    }

    private fun buildTypingBar(root: FrameLayout, d: Float) {
        typingField = object : EditText(this) {
            // Back with the IME up arrives here before the IME eats it; use it to close the bar in one press.
            override fun onKeyPreIme(keyCode: Int, event: KeyEvent): Boolean {
                if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP && typing) {
                    closeTyping()
                    return true
                }
                return super.onKeyPreIme(keyCode, event)
            }
        }.apply {
            setHint(R.string.pad_type_hint)
            setSingleLine(true)
            // Visible-password + no-suggestions makes the IME commit each character at once and
            // never rewrite earlier text, which has already gone to the PC and cannot be taken back.
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0x99FFFFFF.toInt())
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable) {
                    if (!typingGuard) mirrorTyped(s)
                }
            })
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) { sendEnter(); true } else false
            }
            setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_ENTER) {
                    if (event.action == KeyEvent.ACTION_DOWN) sendEnter()
                    true
                } else false
            }
        }
        val done = Button(this).apply {
            setText(R.string.pad_type_done)
            setOnClickListener { closeTyping() }
        }
        typingBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xE6202020.toInt())
            setPadding((12 * d).toInt(), (6 * d).toInt(), (12 * d).toInt(), (6 * d).toInt())
            visibility = View.GONE
            addView(typingField, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(done, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            // Lift the bar above the IME (and the nav bar), since the window is edge to edge.
            val basePad = paddingBottom
            ViewCompat.setOnApplyWindowInsetsListener(this) { v, insets ->
                val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
                val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
                v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, basePad + maxOf(ime, bars))
                insets
            }
        }
        root.addView(typingBar, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
    }

    private fun openTyping() {
        if (typing || transport?.supportsTyping != true) return
        // Nothing may stay held while the keyboard covers the pad.
        releaseEverything()
        typing = true
        typingBackCallback.isEnabled = true
        typingGuard = true
        typingField.setText("")
        typingGuard = false
        typedMirror = ""
        typingBar.visibility = View.VISIBLE
        typingField.requestFocus()
        // Let the bars show with the IME instead of fighting it; closeTyping() restores immersive.
        WindowInsetsControllerCompat(window, typingField).show(WindowInsetsCompat.Type.ime())
        typingBar.requestApplyInsets()
    }

    private fun closeTyping() {
        if (!typing) return
        typing = false
        typingBackCallback.isEnabled = false
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(typingField.windowToken, 0)
        typingField.clearFocus()
        typingBar.visibility = View.GONE
        goImmersive()
    }

    /** Sends whatever changed between [typedMirror] and [now]: deletions as Backspace, insertions as keys. */
    private fun mirrorTyped(now: Editable) {
        val old = typedMirror
        val new = now.toString()
        var prefix = 0
        val maxPrefix = minOf(old.length, new.length)
        while (prefix < maxPrefix && old[prefix] == new[prefix]) prefix++
        var suffix = 0
        val maxSuffix = maxPrefix - prefix
        while (suffix < maxSuffix && old[old.length - 1 - suffix] == new[new.length - 1 - suffix]) suffix++
        val deleted = old.length - prefix - suffix
        val inserted = new.substring(prefix, new.length - suffix)

        if (deleted > 0) transport?.pressBackspace(deleted)
        val strokes = ArrayList<KeyStroke>(inserted.length)
        var firstBad: String? = null
        var i = 0
        while (i < inserted.length) {
            val cp = inserted.codePointAt(i)
            val len = Character.charCount(cp)
            val stroke = if (len == 1) strokeFor(inserted[i]) else null
            if (stroke != null) strokes.add(stroke) else if (firstBad == null) firstBad = inserted.substring(i, i + len)
            i += len
        }
        if (strokes.isNotEmpty()) transport?.typeKeys(strokes)

        if (firstBad != null) {
            Toast.makeText(this, getString(R.string.pad_type_unsupported, firstBad), Toast.LENGTH_SHORT).show()
            // Drop the skipped characters so the field matches what the PC received; otherwise a later
            // deletion of one would send a Backspace for a key that was never typed.
            typingGuard = true
            var j = now.length
            while (j > 0) {
                val cp = Character.codePointBefore(now, j)
                val len = Character.charCount(cp)
                if (len > 1 || strokeFor(cp.toChar()) == null) now.delete(j - len, j)
                j -= len
            }
            typingGuard = false
        }
        typedMirror = now.toString()
    }

    /** Enter goes to the PC and the field empties without emitting Backspaces for what was typed. */
    private fun sendEnter() {
        strokeFor('\n')?.let { transport?.typeKeys(listOf(it)) }
        typingGuard = true
        typingField.setText("")
        typingGuard = false
        typedMirror = ""
    }

    private fun showLayoutPicker() {
        // Nothing may stay held while a dialog covers the pad.
        releaseEverything()
        val store = LayoutStore(this)
        LayoutPicker.show(this, store, store.activeId) { picked ->
            store.activeId = picked.id
            applyLayoutAndSettings()
        }
    }

    private fun sendState(state: PadState) {
        outgoing.copyFrom(state)

        // The surface sets both the analog trigger value and the digital L2/R2
        // bit, because a touch button has no travel. Some hosts honour both and
        // register a double press, so dropping the digital half is the escape
        // hatch.
        if (!prefs.digitalTriggers) {
            outgoing.setButton(PadButton.L2, false)
            outgoing.setButton(PadButton.R2, false)
        }

        transport?.submit(outgoing)
    }

    private fun releaseEverything() {
        pad.releaseAll()
        outgoing.reset()
        transport?.submit(outgoing)
    }

    private fun goImmersive() {
        WindowInsetsControllerCompat(window, pad).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }
}

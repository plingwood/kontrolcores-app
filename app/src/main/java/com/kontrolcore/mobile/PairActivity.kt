package com.kontrolcore.mobile

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.kontrolcore.mobile.core.NtfyClient
import com.kontrolcore.mobile.core.PairingLink
import java.util.concurrent.Executors

/**
 * Setup (SET-01 to SET-04): welcome, scan or enter the code, confirm what is being paired, check that the alert server can be reached before saving anything,
 * show what this phone can do, then ask for notification permission with the reason first. The setup key goes into the Keystore and is never shown again.
 */
class PairActivity : AppCompatActivity() {
    private lateinit var holder: LinearLayout
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var link: PairingLink? = null
    private var error = ""
    private var busy = false
    private var step = "welcome"

    private val scanner = registerForActivityResult(ScanContract()) { result -> result.contents?.let { handle(it) } ?: run { error = "No code was scanned. You can type or paste the link instead."; show("welcome") } }
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (!granted) Settings.askedNotifications = true; show("done") }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!MainActivity.screenshotsAllowed) window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val scroll = ScrollView(this); scroll.setBackgroundColor(c(R.color.kc_bg)); scroll.isFillViewport = true
        holder = LinearLayout(this); holder.orientation = LinearLayout.VERTICAL
        holder.setPadding(dp(24), dp(24), dp(24), dp(24))
        scroll.addView(holder, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, i -> val b = i.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()); v.updatePadding(top = b.top, bottom = b.bottom, left = b.left, right = b.right); i }
        setContentView(scroll)
        step = savedInstanceState?.getString("step") ?: "welcome"
        if (step == "confirm" || step == "done" || step == "notify") step = "welcome"
        show(step)
    }

    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.putString("step", step) }

    private fun show(s: String) {
        step = s
        holder.removeAllViews()
        when (s) {
            "welcome" -> welcome()
            "paste" -> paste()
            "confirm" -> confirm()
            "notify" -> notifyStep()
            "done" -> done()
        }
    }

    private fun errorLine() { if (error.isNotEmpty()) { holder.space(8); holder.card(pad = 12) { pill("Could not continue", R.color.kc_critical); space(6); text(error, T.SECOND) } } }

    private fun welcome() {
        holder.addView(android.widget.ImageView(this).apply { setImageResource(R.drawable.logo_inset); contentDescription = "KontrolCore" }, LinearLayout.LayoutParams(dp(72), dp(72)))
        holder.space(16)
        holder.text("KontrolCore on your phone", T.TITLE) { heading() }
        holder.space(8)
        holder.text("See what needs attention, acknowledge alerts, and start or stop runs, from your phone.", T.BODY)
        holder.space(16)
        holder.card {
            text("What you need", T.LABEL); space(6)
            text("KontrolCore open on your computer, with Alerts, Phone control switched on and a pairing code showing.", T.SECOND)
            space(8)
            text("Alerts and commands travel through an alert server (ntfy.sh by default), a third-party service. Your commands carry a one-time code, and the key stays in this phone's secure hardware.", T.SECOND)
        }
        errorLine()
        holder.space(16)
        holder.button("Scan the code") { error = ""; scan() }
        holder.space(8)
        holder.button("Enter the link instead", BtnKind.SECONDARY) { error = ""; show("paste") }
    }

    private fun scan() { scanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setPrompt("Point the camera at the code in KontrolCore").setBeepEnabled(false).setOrientationLocked(true)) }

    private fun paste() {
        holder.text("Enter the link", T.TITLE) { heading() }
        holder.space(8)
        holder.text("In KontrolCore, open the pairing window and copy the link that starts with kontrolcore://pair.", T.SECOND)
        holder.space(12)
        val e = EditText(this).apply { hint = "kontrolcore://pair?…"; minHeight = dp(48); setTextColor(c(R.color.kc_text)); setHintTextColor(c(R.color.kc_dim)); setSingleLine(); isFocusableInTouchMode = true }
        holder.addView(e, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        errorLine()
        holder.space(12)
        holder.button("Continue") { handle(e.text.toString()) }
        holder.space(8)
        holder.button("Back", BtnKind.TEXT) { error = ""; show("welcome") }
    }

    private fun handle(text: String) {
        when (val r = PairingLink.check(text)) {
            is PairingLink.Result.Refused -> { error = r.why; show(if (step == "paste") "paste" else "welcome") }
            is PairingLink.Result.Ok -> {
                val existing = Store.workspaces().firstOrNull { it.topic == r.link.topic && (it.server ?: "") == (r.link.server ?: "") }
                if (existing != null) { error = "This code is already connected as \"${existing.name}\"."; show("welcome"); return }
                link = r.link; error = ""; show("confirm")
            }
        }
    }

    private fun confirm() {
        val l = link ?: return show("welcome")
        holder.text("Connect this phone?", T.TITLE) { heading() }
        holder.space(12)
        holder.card {
            fact("Alert server", l.server?.removePrefix("https://") ?: "ntfy.sh (public)")
            fact("Topic", l.topic.take(3) + "…")
            fact("Can do", "Acknowledge, mute, run and stop")
        }
        holder.space(12)
        holder.text("Name for this workspace", T.LABEL)
        val name = EditText(this).apply { setText("My workspace"); setSingleLine(); minHeight = dp(48); setTextColor(c(R.color.kc_text)) }
        holder.addView(name, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        holder.space(4)
        holder.text("Only connect if you made this code yourself in KontrolCore. Anyone with it can send commands to your computer.", T.META)
        errorLine()
        holder.space(16)
        if (busy) { holder.text("Checking the connection…", T.SECOND); holder.space(8); holder.progress(null) }
        else {
            holder.button("Connect") { connect(l, name.text.toString()) }
            holder.space(8)
            holder.button("Cancel", BtnKind.TEXT) { link = null; error = ""; show("welcome") }
        }
    }

    private fun connect(l: PairingLink, name: String) {
        Gate.require(this, "Unlock to keep the key safe", force = true, onFail = { if (it.isNotEmpty()) { error = it; show("confirm") } }) {
            busy = true; error = ""; show("confirm")
            io.execute {
                // Nothing is saved until the alert server answers: a code that cannot work is found now, not on the first alert (SET-03).
                val problem: String? = try {
                    NtfyClient(NtfyAddressOf.url(l)).poll("all"); null
                } catch (e: NtfyClient.HttpError) { if (e.code == 401 || e.code == 403) "The alert server refused access (${e.code}). The code may belong to a private server that needs a sign-in." else "The alert server answered ${e.code}. Try again in a moment." }
                catch (e: Exception) { "Could not reach the alert server. Check this phone's connection and try again." }
                main.post {
                    busy = false
                    if (problem != null) { error = problem; show("confirm"); return@post }
                    try {
                        val ws = Store.add(name, l.topic, l.server)
                        Vault.save(applicationContext, ws.id, l.secret)
                        Store.setActive(ws.id)
                        Sync.refresh(applicationContext, ws.id)
                        Background.apply(applicationContext)
                        Diag.log("pair", "connected ${ws.id.take(4)}")
                        askNotifications()
                    } catch (e: Exception) {
                        Store.workspaces().lastOrNull { it.topic == l.topic }?.let { Store.remove(it.id) }
                        error = "This phone could not keep the key safe: ${e.message ?: e.javaClass.simpleName}"; show("confirm")
                    }
                }
            }
        }
    }

    private fun askNotifications() {
        val need = Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (need && !Settings.askedNotifications) show("notify") else show("done")
    }

    private fun notifyStep() {
        holder.text("Get alerts when it matters", T.TITLE) { heading() }
        holder.space(8)
        holder.text("KontrolCore sends a notification when an automation starts failing, so you do not have to keep the app open. You choose which kinds in More, Notifications. Details stay hidden on the lock screen by default.", T.BODY)
        holder.space(16)
        holder.button("Allow notifications") { Settings.askedNotifications = true; notifications.launch(Manifest.permission.POST_NOTIFICATIONS) }
        holder.space(8)
        holder.button("Not now", BtnKind.TEXT) { Settings.askedNotifications = true; show("done") }
    }

    private fun done() {
        holder.text("You are connected", T.TITLE) { heading() }
        holder.space(8)
        val ws = Store.active()
        holder.card {
            fact("Workspace", ws?.name ?: "—")
            fact("Role on this phone", "Operator")
            fact("Alerts", "Delivered as they happen")
        }
        holder.space(8)
        holder.text("Not everything is available over this connection: runners, queues and screenshots are not, and the app says so where they would be.", T.META)
        holder.space(16)
        holder.button("Open KontrolCore") { finish() }
    }

}

private object NtfyAddressOf { fun url(l: PairingLink) = com.kontrolcore.mobile.core.NtfyAddress.topicUrl(l.server ?: com.kontrolcore.mobile.core.NtfyAddress.DEFAULT, l.topic) }

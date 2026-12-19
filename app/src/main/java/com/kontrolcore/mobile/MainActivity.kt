package com.kontrolcore.mobile

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.navigation.NavigationBarView
import com.google.android.material.navigationrail.NavigationRailView
import com.google.android.material.snackbar.Snackbar

/**
 * The one activity: five destinations (Home, Alerts, Runs, Launch, More) in a bottom bar on a phone and a rail on a wider screen (NAV-01 to NAV-03), detail screens
 * pushed on top, a lock in front when the app lock is on, and deep links from notifications that open exactly the thing, in the right workspace, after the lock.
 */
class MainActivity : AppCompatActivity() {
    private lateinit var container: FrameLayout
    private lateinit var navView: NavigationBarView
    private lateinit var cover: FrameLayout
    private val containerId = View.generateViewId()
    private var locked = false
    private var pendingLink: Intent? = null
    private var pairing = false

    private val tabs = listOf("home" to R.id.nav_home, "alerts" to R.id.nav_alerts, "runs" to R.id.nav_runs, "launch" to R.id.nav_launch, "more" to R.id.nav_more)
    private val wide get() = resources.configuration.screenWidthDp >= 600

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Alerts name private systems: no screenshots or recents thumbnails (SEC-04). Tests switch this off to take pictures.
        if (!screenshotsAllowed) window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val light = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) != android.content.res.Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).apply { isAppearanceLightStatusBars = light; isAppearanceLightNavigationBars = light }

        val frame = FrameLayout(this)
        frame.setBackgroundColor(c(R.color.kc_bg))
        val shell = LinearLayout(this)
        shell.orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        container = FrameLayout(this).apply { id = containerId }
        navView = if (wide) NavigationRailView(this).apply { labelVisibilityMode = NavigationBarView.LABEL_VISIBILITY_LABELED } else BottomNavigationView(this)
        navView.inflateMenu(R.menu.nav)
        navView.labelVisibilityMode = NavigationBarView.LABEL_VISIBILITY_LABELED
        navView.setBackgroundColor(c(R.color.kc_card))
        navView.itemActiveIndicatorColor = android.content.res.ColorStateList.valueOf(c(R.color.kc_selected))
        val tint = android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_selected), intArrayOf()), intArrayOf(c(R.color.kc_text), c(R.color.kc_dim)))
        navView.itemIconTintList = tint; navView.itemTextColor = tint
        navView.setOnItemSelectedListener { item -> val key = tabs.first { it.second == item.itemId }.first; showTab(key, userPick = true); true }
        if (wide) {
            shell.addView(navView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
            shell.addView(container, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        } else {
            shell.addView(container, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            shell.addView(navView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            ViewCompat.setOnApplyWindowInsetsListener(navView) { v, insets ->
                v.updatePadding(bottom = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom); insets
            }
        }
        frame.addView(shell, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        cover = FrameLayout(this).apply { setBackgroundColor(c(R.color.kc_bg)); visibility = View.GONE; isClickable = true; isFocusable = true }
        cover.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = android.view.Gravity.CENTER
            text("KontrolCore is locked", T.HEAD) { gravity = android.view.Gravity.CENTER }
            space(8)
            text("Unlock to see your alerts and runs.", T.SECOND) { gravity = android.view.Gravity.CENTER }
            space(16)
            button("Unlock") { unlock() }.apply { layoutParams = LinearLayout.LayoutParams(dp(200), ViewGroup.LayoutParams.WRAP_CONTENT) }
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        frame.addView(cover, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(frame)

        supportFragmentManager.addOnBackStackChangedListener { updateNav() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (supportFragmentManager.backStackEntryCount > 0) supportFragmentManager.popBackStack()
                else if (Settings.tab != "home") { navView.selectedItemId = R.id.nav_home }
                else finish()
            }
        })

        if (savedInstanceState == null) {
            locked = Settings.appLock && Store.hasWorkspace()
            pendingLink = intent
            showTab(Settings.tab.takeIf { k -> tabs.any { it.first == k } } ?: "home", userPick = false)
        } else locked = Settings.appLock && !Gate.fresh()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingLink = intent
        if (!locked) handleLink()
    }

    override fun onStart() {
        super.onStart()
        Store.listen(::onStore)
        Sync.refreshAll(this, false)
        if (!Store.hasWorkspace()) { if (!pairing) { pairing = true; startActivity(Intent(this, PairActivity::class.java)) }; return }
        pairing = false
        if (Settings.appLock && !Gate.fresh() && !Gate.bypassForTests) locked = true
        applyLock()
        if (locked) unlock() else handleLink()
        Background.apply(this)
    }

    override fun onStop() {
        super.onStop()
        Store.unlisten(::onStore)
    }

    private fun onStore() {
        // The alerts badge follows the Open count of the active workspace; a person never has to open Alerts to know something needs them.
        val ws = Store.active() ?: return
        val open = Store.derived(ws.id).counts.open
        val badge = navView.getOrCreateBadge(R.id.nav_alerts)
        if (open > 0) { badge.isVisible = true; badge.number = open; badge.backgroundColor = c(R.color.kc_critical); badge.badgeTextColor = c(R.color.kc_bg) } else badge.isVisible = false
        navView.menu.findItem(R.id.nav_alerts)?.contentDescription = if (open > 0) "Alerts, $open open" else "Alerts"
    }

    private fun applyLock() { cover.visibility = if (locked) View.VISIBLE else View.GONE }

    private fun unlock() {
        Gate.require(this, "Unlock KontrolCore", force = false, onFail = { /* stays locked; the Unlock button asks again */ }) {
            locked = false; applyLock(); handleLink(); onStore()
        }
    }

    // ---- navigation ----

    private fun updateNav() {
        val deep = supportFragmentManager.backStackEntryCount > 0
        navView.visibility = if (deep && !wide) View.GONE else View.VISIBLE
    }

    fun showTab(key: String, userPick: Boolean) {
        Settings.tab = key
        val fm = supportFragmentManager
        fm.popBackStack(null, androidx.fragment.app.FragmentManager.POP_BACK_STACK_INCLUSIVE)
        val f: Fragment = when (key) { "alerts" -> AlertsScreen(); "runs" -> RunsScreen(); "launch" -> LaunchScreen(); "more" -> MoreScreen(); else -> HomeScreen() }
        fm.beginTransaction().replace(containerId, f, "tab-$key").commitAllowingStateLoss()
        val id = tabs.first { it.first == key }.second
        if (navView.selectedItemId != id) navView.menu.findItem(id)?.isChecked = true
        updateNav(); onStore()
    }

    fun push(f: Fragment) {
        supportFragmentManager.beginTransaction().setCustomAnimations(0, 0, 0, 0).replace(containerId, f).addToBackStack(null).commitAllowingStateLoss()
    }

    fun back() { onBackPressedDispatcher.onBackPressed() }

    fun openIncident(id: String) = push(IncidentScreen.of(id))
    fun openFailure(id: String) = push(FailureScreen.of(id))
    fun openRun(id: String) = push(RunScreen.of(id))
    fun openReview(name: String, kind: String) = push(ReviewScreen.of(name, kind))
    fun openActivity() = push(ActivityScreen())
    fun openConnections() = push(ConnectionsScreen())
    fun openNotifications() = push(NotificationSettingsScreen())
    fun openSecurity() = push(SecurityScreen())
    fun openHelp() = push(HelpScreen())
    fun openAppearance() = push(AppearanceScreen())

    private fun handleLink() {
        val i = pendingLink ?: return
        pendingLink = null
        val data = i.data ?: return
        if (data.scheme != "kontrolcore") return
        val kind = data.host ?: return
        val id = data.pathSegments?.firstOrNull() ?: ""
        data.getQueryParameter("ws")?.let { w -> if (Store.get(w) != null) Store.setActive(w) }
        when (kind) {
            "incident" -> { showTab("alerts", false); if (Store.derived(Store.active()?.id ?: return).incidents.any { it.id == id }) openIncident(id) else toast("That alert is no longer on this phone.") }
            "run" -> { showTab("runs", false); openRun(id) }
            "runs" -> showTab("runs", false)
            "launch" -> { showTab("launch", false); if (id.isNotEmpty() && id != "all") openReview(id, "") }
            "activity" -> { showTab("more", false); openActivity() }
        }
    }

    fun toast(text: String, action: String? = null, onAction: (() -> Unit)? = null) {
        val s = Snackbar.make(container, text, Snackbar.LENGTH_LONG)
        s.setBackgroundTint(c(R.color.kc_card)); s.setTextColor(c(R.color.kc_text)); s.setActionTextColor(c(R.color.kc_link))
        if (action != null && onAction != null) s.setAction(action) { onAction() }
        s.show()
    }

    companion object {
        /** Tests switch the screen-capture block off to take pictures. */
        @JvmField var screenshotsAllowed = false
    }
}


package com.kontrolcore.mobile

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.kontrolcore.mobile.core.NtfyMessage
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/**
 * Drives the real screens with sample data: what the functional design says must be true on screen (honest states, nothing all-clear it cannot stand behind,
 * a disabled action says why) and, as a side effect, writes pictures to build/screens to look at without a phone.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xxhdpi")
class AppFlowTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private var seq = 0
    private val now get() = System.currentTimeMillis() / 1000

    private fun msg(title: String, body: String, ago: Long, tags: List<String> = emptyList()) = NtfyMessage("m${++seq}", now - ago, "message", title, body, tags, 3, emptyList(), "")

    @Before fun setUp() {
        Settings.init(app); Store.resetForTests(app); Store.init(app)
        Store.quiet = true; Store.networkOnline = true; Gate.bypassForTests = true; MainActivity.screenshotsAllowed = true
        Settings.appLock = false; Settings.readOnly = false; Settings.theme = "light"
        Settings.setAlertsFilter(com.kontrolcore.mobile.core.IncidentBook.Filter()); Settings.tab = "home"; Settings.runsTab = com.kontrolcore.mobile.core.RunBook.Tab.ACTIVE
    }

    private var controller: org.robolectric.android.controller.ActivityController<MainActivity>? = null

    @After fun tearDown() {
        shadowOf(Looper.getMainLooper()).idle()
        runCatching { controller?.pause()?.stop()?.destroy() }
        Store.quiet = false; Gate.bypassForTests = false
    }

    private fun seed(live: Boolean): Workspace {
        val ws = Store.add("Production", "abcdefghijklmnop", null)
        Store.addMessage(ws.id, msg("\"Checkout flow\" has failed 4 times in a row", "Step: Click \"Pay now\"\nElement not found: button#pay\nhttps://shop.example/checkout", 240))
        Store.addMessage(ws.id, msg("\"Login\" needs a look", "Step: Wait for dashboard\nThe page is asking for a sign-in", 3600))
        Store.addMessage(ws.id, msg("\"Nightly sync\" recovered", "After 2 failed runs", 7200))
        if (live) { Store.heard(ws.id, now); Store.polled(ws.id, now) }
        return ws
    }

    private fun start(): MainActivity {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        controller = c
        shadowOf(Looper.getMainLooper()).idle()
        return c.get()
    }

    private fun texts(v: View, out: MutableList<String> = ArrayList()): List<String> {
        if (v.visibility != View.VISIBLE) return out
        if (v is TextView) out.add(v.text.toString())
        if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), out)
        return out
    }

    private fun on(a: MainActivity): List<String> { shadowOf(Looper.getMainLooper()).idle(); return texts(a.window.decorView) }

    private fun snap(a: MainActivity, name: String) {
        val v = a.window.decorView
        val dm = a.resources.displayMetrics
        v.measure(View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, dm.widthPixels, dm.heightPixels)
        val bmp = Bitmap.createBitmap(dm.widthPixels, dm.heightPixels, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        File("build/screens").mkdirs()
        FileOutputStream(File("build/screens/$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun homeShowsWhatNeedsAttentionAndPicturesTheScreens() {
        seed(live = true)
        val a = start()
        val t = on(a)
        assertTrue(t.toString(), t.any { it.contains("2 alerts need attention") || it.contains("alerts need attention") })
        assertTrue(t.contains("Last 24 hours"))
        assertTrue("Queue is honest about not being available", t.contains("—"))
        snap(a, "home")
        for (tab in listOf("alerts", "runs", "launch", "more")) { a.showTab(tab, true); on(a); snap(a, tab) }
    }

    @Test fun neverSaysAllClearWhenNotLive() {
        Store.add("Production", "abcdefghijklmnop", null)
        val a = start()
        val t = on(a)
        assertFalse(t.toString(), t.any { it.contains("Nothing needs attention") })
        assertTrue(t.any { it.contains("Cannot confirm") })
    }

    @Test fun saysAllClearOnlyWhenLiveAndEmpty() {
        val ws = Store.add("Production", "abcdefghijklmnop", null)
        Store.heard(ws.id, now); Store.polled(ws.id, now)
        val t = on(start())
        assertTrue(t.toString(), t.any { it.contains("Nothing needs attention") })
    }

    @Test fun incidentDetailOffersActionsAndExplainsWhenBlocked() {
        val ws = seed(live = false)
        val a = start()
        val id = Store.derived(ws.id).incidents.first { it.name == "Checkout flow" }.id
        a.openIncident(id)
        val t = on(a)
        assertTrue(t.contains("Checkout flow"))
        assertTrue(t.contains("Acknowledge"))
        assertTrue("says why it cannot act", t.any { it.contains("cannot be verified") || it.contains("offline", true) })
        assertTrue(t.contains("Latest failure"))
        assertTrue(t.contains("Activity"))
        snap(a, "incident")
        a.openFailure(id)
        val f = on(a)
        assertTrue("screenshot absence is stated, not faked", f.any { it.contains("screenshot", true) })
        snap(a, "failure")
    }

    @Test fun readOnlyPhoneCannotLaunchAndSaysSo() {
        val ws = seed(live = true)
        Settings.readOnly = true
        val a = start()
        a.openReview("Checkout flow", "")
        val t = on(a)
        assertTrue(t.contains("Checkout flow"))
        assertTrue(t.toString(), t.any { it.contains("read-only", true) })
        snap(a, "review")
    }

    @Test fun launchReviewNamesTheExactTarget() {
        seed(live = true)
        val a = start()
        a.openReview("Checkout flow", "")
        val t = on(a)
        assertTrue(t.contains("Production")); assertTrue(t.contains("Start run"))
    }

    @Test fun runsListHistoryShowsReportedRun() {
        val ws = seed(live = true)
        Settings.runsTab = com.kontrolcore.mobile.core.RunBook.Tab.FAILED
        val a = start()
        a.showTab("runs", true)
        val t = on(a)
        assertTrue(t.toString(), t.any { it.contains("Checkout flow") })
    }

    @Test @Config(qualifiers = "w360dp-h740dp-night-xxhdpi") fun darkLayout() {
        seed(live = true)
        Settings.theme = "system"
        val a = start()
        on(a); snap(a, "home-dark")
        a.showTab("alerts", true); on(a); snap(a, "alerts-dark")
    }

    @Test @Config(qualifiers = "w900dp-h640dp-mdpi") fun wideScreensUseARail() {
        seed(live = true)
        val a = start()
        assertTrue(on(a).contains("Home"))
        snap(a, "home-wide")
    }

    @Test fun moreScreensRender() {
        seed(live = true)
        val a = start()
        a.openConnections(); assertTrue(on(a).any { it.contains("Runners and machines") }); snap(a, "connections")
        a.openNotifications(); assertTrue(on(a).contains("Channels")); snap(a, "notifications")
        a.openSecurity(); assertTrue(on(a).contains("App lock")); snap(a, "security")
        a.openActivity(); on(a)
        a.openHelp(); assertTrue(on(a).any { it.contains("Diagnostics") })
    }
}

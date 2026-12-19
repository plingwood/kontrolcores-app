package com.kontrolcore.mobile

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.ColorRes
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.kontrolcore.mobile.core.Health
import com.kontrolcore.mobile.core.IncidentState
import com.kontrolcore.mobile.core.Link
import com.kontrolcore.mobile.core.RunState
import com.kontrolcore.mobile.core.Severity
import kotlin.math.roundToInt

// ---- the small view toolkit: screens are built in code from these, so every one has the same type scale (24/20/16/14/12 sp), spacing (4/8 dp grid, 16 dp padding) and 48 dp targets ----

fun Context.dp(n: Int): Int = (n * resources.displayMetrics.density).roundToInt()
fun Context.c(@ColorRes id: Int): Int = ContextCompat.getColor(this, id)

/** The FD's type scale. */
enum class T(val sp: Float, val bold: Boolean, @ColorRes val color: Int) {
    TITLE(24f, true, R.color.kc_text), HEAD(20f, true, R.color.kc_text), BODY(16f, false, R.color.kc_text), STRONG(16f, true, R.color.kc_text),
    SECOND(14f, false, R.color.kc_dim), SECOND_STRONG(14f, true, R.color.kc_text), META(12f, false, R.color.kc_dim), LINK(14f, true, R.color.kc_link), LABEL(12f, true, R.color.kc_dim)
}

fun ViewGroup.text(s: CharSequence, t: T = T.BODY, block: TextView.() -> Unit = {}): TextView {
    val v = TextView(context)
    v.text = s
    v.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.sp)
    v.setTextColor(context.c(t.color))
    if (t.bold) v.typeface = Typeface.create(v.typeface, Typeface.BOLD)
    v.includeFontPadding = false
    v.setLineSpacing(0f, 1.15f)
    addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    v.block()
    return v
}

fun TextView.heading() { ViewCompat.setAccessibilityHeading(this, true) }

fun View.margins(l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0) {
    val p = layoutParams as? ViewGroup.MarginLayoutParams ?: return
    p.setMargins(context.dp(l), context.dp(t), context.dp(r), context.dp(b)); layoutParams = p
}

fun ViewGroup.vstack(pad: Int = 0, block: LinearLayout.() -> Unit = {}): LinearLayout {
    val v = LinearLayout(context); v.orientation = LinearLayout.VERTICAL
    v.setPadding(context.dp(pad), context.dp(pad), context.dp(pad), context.dp(pad))
    addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    v.block(); return v
}

fun ViewGroup.hstack(gravity: Int = Gravity.CENTER_VERTICAL, block: LinearLayout.() -> Unit = {}): LinearLayout {
    val v = LinearLayout(context); v.orientation = LinearLayout.HORIZONTAL; v.gravity = gravity
    addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    v.block(); return v
}

fun View.weight(w: Float = 1f) { val old = layoutParams as? ViewGroup.MarginLayoutParams; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w).also { if (old != null) it.setMargins(old.leftMargin, old.topMargin, old.rightMargin, old.bottomMargin) } }

fun ViewGroup.space(h: Int) { val horizontal = (this as? LinearLayout)?.orientation == LinearLayout.HORIZONTAL; addView(View(context), if (horizontal) LinearLayout.LayoutParams(context.dp(h), 1) else LinearLayout.LayoutParams(1, context.dp(h))) }

/** A rounded card on the card colour with a faint outline; tapping it (if [onClick] is given) is a 48 dp+ target with a role and a name for TalkBack. */
fun ViewGroup.card(onClick: (() -> Unit)? = null, pad: Int = 16, block: LinearLayout.() -> Unit): MaterialCardView {
    val card = MaterialCardView(context)
    card.radius = context.dp(14).toFloat()
    card.cardElevation = 0f
    card.setCardBackgroundColor(context.c(R.color.kc_card))
    card.strokeColor = context.c(R.color.kc_stroke)
    card.strokeWidth = context.dp(1)
    val inner = LinearLayout(context); inner.orientation = LinearLayout.VERTICAL
    inner.setPadding(context.dp(pad), context.dp(pad), context.dp(pad), context.dp(pad))
    card.addView(inner, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    inner.block()
    if (onClick != null) { card.isClickable = true; card.isFocusable = true; card.setOnClickListener { onClick() } }
    return card
}

/** A small label with a tinted background: state and severity words (never colour alone). */
fun ViewGroup.pill(label: String, @ColorRes color: Int, block: TextView.() -> Unit = {}): TextView {
    val v = TextView(context)
    v.text = label
    v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
    v.typeface = Typeface.create(v.typeface, Typeface.BOLD)
    v.setTextColor(context.c(color))
    v.setPadding(context.dp(10), context.dp(4), context.dp(10), context.dp(4))
    v.background = GradientDrawable().apply { cornerRadius = context.dp(12).toFloat(); setColor((context.c(color) and 0x00FFFFFF) or 0x26000000) }
    v.includeFontPadding = false
    addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    v.block(); return v
}

enum class BtnKind { PRIMARY, SECONDARY, DANGER, TEXT }

fun ViewGroup.button(label: String, kind: BtnKind = BtnKind.PRIMARY, enabled: Boolean = true, onClick: () -> Unit): MaterialButton {
    val b = MaterialButton(context)
    b.text = label; b.isAllCaps = false
    b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
    b.minHeight = context.dp(48); b.minimumHeight = context.dp(48)
    b.cornerRadius = context.dp(24)
    b.insetTop = 0; b.insetBottom = 0
    when (kind) {
        BtnKind.PRIMARY -> { b.backgroundTintList = ColorStateList.valueOf(context.c(R.color.kc_accent)); b.setTextColor(context.c(R.color.kc_on_accent)) }
        BtnKind.SECONDARY -> { b.backgroundTintList = ColorStateList.valueOf(context.c(R.color.kc_card)); b.setTextColor(context.c(R.color.kc_accent)); b.strokeColor = ColorStateList.valueOf(context.c(R.color.kc_stroke)); b.strokeWidth = context.dp(1) }
        BtnKind.DANGER -> { b.backgroundTintList = ColorStateList.valueOf(context.c(R.color.kc_critical)); b.setTextColor(context.c(R.color.kc_bg)) }
        BtnKind.TEXT -> { b.backgroundTintList = ColorStateList.valueOf(0); b.setTextColor(context.c(R.color.kc_link)) }
    }
    b.isEnabled = enabled
    if (!enabled) b.alpha = 0.6f
    b.setOnClickListener { onClick() }
    addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { if ((this as? LinearLayout)?.orientation == LinearLayout.VERTICAL) it.bottomMargin = context.dp(8) })
    return b
}

fun ViewGroup.progress(percent: Int?): LinearProgressIndicator {
    val p = LinearProgressIndicator(context)
    p.trackThickness = context.dp(6); p.trackCornerRadius = context.dp(3)
    p.setIndicatorColor(context.c(R.color.kc_accent)); p.trackColor = context.c(R.color.kc_stroke)
    if (percent == null) p.isIndeterminate = true else { p.isIndeterminate = false; p.progress = percent }
    addView(p, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    return p
}

fun ViewGroup.chipRow(items: List<Pair<String, Boolean>>, onPick: (Int) -> Unit): ChipGroup {
    val g = ChipGroup(context); g.isSingleLine = false; g.chipSpacingHorizontal = context.dp(8)
    for ((i, it) in items.withIndex()) {
        val ch = Chip(context)
        ch.text = it.first; ch.isCheckable = false; ch.isChecked = it.second
        ch.minimumHeight = context.dp(48); ch.chipMinHeight = context.dp(40).toFloat(); ch.ensureAccessibleTouchTarget(context.dp(48))
        ch.chipBackgroundColor = ColorStateList.valueOf(context.c(if (it.second) R.color.kc_selected else R.color.kc_card))
        ch.setTextColor(context.c(R.color.kc_text)); ch.chipStrokeColor = ColorStateList.valueOf(context.c(R.color.kc_stroke)); ch.chipStrokeWidth = context.dp(1).toFloat()
        ch.contentDescription = it.first + if (it.second) ", selected" else ""
        ch.setOnClickListener { onPick(i) }
        g.addView(ch)
    }
    addView(g, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    return g
}

fun ViewGroup.divider() {
    addView(View(context).apply { setBackgroundColor(context.c(R.color.kc_stroke)) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).also { it.topMargin = context.dp(8); it.bottomMargin = context.dp(8) })
}

/** "Label ........ value" rows for fact cards. */
fun ViewGroup.fact(label: String, value: String, @ColorRes valueColor: Int = R.color.kc_text) {
    hstack {
        minimumHeight = context.dp(32)
        text(label, T.SECOND) { weight(1f) }
        text(value, T.SECOND_STRONG) { setTextColor(context.c(valueColor)); gravity = Gravity.END; layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT); isSingleLine = false }
        isFocusable = true
        contentDescription = "$label: $value"
    }
}

// ---- state words and colours: colour means state, the word always says it too ----

object Look {
    @ColorRes fun severity(s: Severity): Int = when (s) { Severity.CRITICAL, Severity.HIGH -> R.color.kc_critical; Severity.MEDIUM -> R.color.kc_warning; Severity.LOW -> R.color.kc_neutral }
    fun severityWord(s: Severity): String = s.name

    @ColorRes fun state(s: IncidentState): Int = when (s) { IncidentState.OPEN -> R.color.kc_critical; IncidentState.ACKNOWLEDGED -> R.color.kc_warning; IncidentState.RESOLVED -> R.color.kc_success }
    fun stateWord(s: IncidentState): String = s.name.lowercase().replaceFirstChar { it.uppercase() }

    @ColorRes fun run(s: RunState): Int = when (s) {
        RunState.PASSED -> R.color.kc_success; RunState.FAILED, RunState.TIMED_OUT -> R.color.kc_critical
        RunState.RUNNING -> R.color.kc_success; RunState.QUEUED, RunState.STOP_REQUESTED, RunState.UNKNOWN -> R.color.kc_warning; RunState.CANCELLED -> R.color.kc_neutral
    }
    fun runWord(s: RunState): String = when (s) {
        RunState.QUEUED -> "Queued"; RunState.RUNNING -> "Running"; RunState.STOP_REQUESTED -> "Stop requested"; RunState.PASSED -> "Passed"; RunState.FAILED -> "Failed"
        RunState.CANCELLED -> "Cancelled"; RunState.TIMED_OUT -> "Timed out"; RunState.UNKNOWN -> "Waiting for your computer"
    }

    @ColorRes fun link(l: Link): Int = when (l) { Link.LIVE -> R.color.kc_success; Link.STALE, Link.CONNECTING -> R.color.kc_warning; else -> R.color.kc_critical }
    fun linkWord(h: Health, asOf: String): String = when (h.link) {
        Link.LIVE -> "Live · updated $asOf"; Link.STALE -> "Not live · last sync $asOf"; Link.OFFLINE -> "Offline · showing saved information"
        Link.AUTH_REQUIRED -> "Sign-in needed"; Link.SERVICE_UNAVAILABLE -> "Alert server unavailable"; Link.CONNECTING -> "Connecting…"
    }
}

// ---- lists ----

/** A row in a RecyclerView: [key] says which row it is (so a new alert merges in without moving what the person is reading), [data] what it shows. */
data class Row(val key: String, val type: Int, val data: Any)

interface RowView { fun bind(data: Any) }

@android.annotation.SuppressLint("DiffUtilEquals")
class RowAdapter(private val factories: Map<Int, (Context) -> View>) : ListAdapter<Row, RowAdapter.VH>(object : DiffUtil.ItemCallback<Row>() {
    override fun areItemsTheSame(a: Row, b: Row) = a.key == b.key && a.type == b.type
    override fun areContentsTheSame(a: Row, b: Row) = a.data == b.data
}) {
    class VH(v: View) : RecyclerView.ViewHolder(v)
    override fun getItemViewType(position: Int) = getItem(position).type
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = factories.getValue(viewType)(parent.context)
        v.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        return VH(v)
    }
    override fun onBindViewHolder(holder: VH, position: Int) { (holder.itemView as RowView).bind(getItem(position).data) }
}

// ---- screens ----

/** A screen: a top bar (with Up when it is a child), content that fills the rest, insets for edge-to-edge, and a Store listener plus a slow tick while it is on screen. */
abstract class Screen : Fragment() {
    private val main = Handler(Looper.getMainLooper())
    private val refresh: () -> Unit = { if (view != null && isAdded) render() }
    private val tick = object : Runnable { override fun run() { if (view != null && isAdded) { onTick(); main.postDelayed(this, tickMs()) } } }
    protected val host: MainActivity get() = requireActivity() as MainActivity
    protected val ws: Workspace? get() = Store.active()

    abstract val title: String
    open val isChild: Boolean = false
    open fun tickMs(): Long = 15_000L
    open fun onTick() { render() }
    /** Builds the content into [parent] (a vertical stack that scrolls). Called again on every change; the scroll position is kept. */
    abstract fun build(parent: LinearLayout)
    /** Screens with their own list (a RecyclerView) override this and build the whole body themselves. */
    open fun body(ctx: Context): View? = null
    protected open fun toolbarActions(bar: MaterialToolbar) {}

    private lateinit var scroll: ScrollView
    private lateinit var holder: LinearLayout
    private var rootView: LinearLayout? = null
    private var hasCustom = false
    private var refreshLayout: SwipeRefreshLayout? = null
    protected open val pullToRefresh: Boolean = true

    override fun onCreateView(inflater: android.view.LayoutInflater, container: ViewGroup?, savedInstanceState: android.os.Bundle?): View {
        val ctx = requireContext()
        val root = LinearLayout(ctx); root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(ctx.c(R.color.kc_bg))
        val bar = MaterialToolbar(ctx)
        bar.setBackgroundColor(ctx.c(R.color.kc_bg)); bar.setTitleTextColor(ctx.c(R.color.kc_text)); bar.title = title
        bar.setTitleTextAppearance(ctx, com.google.android.material.R.style.TextAppearance_Material3_TitleLarge)
        bar.elevation = 0f
        if (isChild) { bar.navigationIcon = ContextCompat.getDrawable(ctx, R.drawable.ic_back)?.mutate()?.also { it.setTint(ctx.c(R.color.kc_text)) }; bar.navigationContentDescription = "Back"; bar.setNavigationOnClickListener { host.back() } }
        else {
            // The launcher image is large (512 px), and a toolbar logo is drawn at its own size: fix it at 32 dp, with 12 dp to its right for the title.
            val mark = ContextCompat.getDrawable(ctx, R.drawable.ic_launcher)?.mutate()
            if (mark != null) bar.logo = android.graphics.drawable.LayerDrawable(arrayOf(mark)).also { it.setLayerSize(0, ctx.dp(32), ctx.dp(32)); it.setLayerInset(0, 0, 0, ctx.dp(12), 0) }
        }
        toolbarActions(bar)
        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ctx.dp(56)))
        val custom = body(ctx)
        hasCustom = custom != null
        if (custom != null) {
            root.addView(custom, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        } else {
            scroll = ScrollView(ctx); scroll.isFillViewport = false; scroll.clipToPadding = false
            holder = LinearLayout(ctx); holder.orientation = LinearLayout.VERTICAL
            holder.setPadding(ctx.dp(16), ctx.dp(8), ctx.dp(16), ctx.dp(24))
            scroll.addView(holder, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            if (pullToRefresh) {
                val sr = SwipeRefreshLayout(ctx); refreshLayout = sr
                sr.setColorSchemeColors(ctx.c(R.color.kc_accent)); sr.setProgressBackgroundColorSchemeColor(ctx.c(R.color.kc_card))
                sr.setOnRefreshListener { Sync.refreshAll(ctx, true) { sr.isRefreshing = false } }
                sr.addView(scroll, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                root.addView(sr, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            } else root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        rootView = root
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.updatePadding(left = b.left, top = b.top, right = b.right)
            insets
        }
        return root
    }

    override fun onStart() {
        super.onStart()
        Store.listen(refresh)
        render()
        main.postDelayed(tick, tickMs())
    }

    override fun onStop() {
        super.onStop()
        Store.unlisten(refresh)
        main.removeCallbacks(tick)
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden) render()
    }

    protected fun render() {
        val v = view ?: return
        if (isHidden) return
        if (hasCustom) { onRenderBody(); return }
        if (!this::holder.isInitialized) return
        val y = scroll.scrollY
        holder.removeAllViews()
        build(holder)
        scroll.post { scroll.scrollTo(0, y) }
    }

    /** Screens with their own list update it here. */
    open fun onRenderBody() {}
}

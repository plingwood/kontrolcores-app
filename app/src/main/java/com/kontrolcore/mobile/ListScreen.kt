package com.kontrolcore.mobile

import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout

/** A screen that is a list under a header (Alerts, Runs, Launch). New data is merged by row key so what the person is reading does not jump (ALT-01, AC-04). */
abstract class ListScreen : Screen() {
    private lateinit var headerHolder: LinearLayout
    private lateinit var recycler: RecyclerView
    private lateinit var emptyHolder: LinearLayout
    private lateinit var adapter: RowAdapter
    private var searchBox: EditText? = null
    private var typing = false

    abstract fun header(parent: LinearLayout)
    abstract fun rows(): List<Row>
    abstract fun factories(): Map<Int, (Context) -> View>
    abstract fun emptyState(parent: LinearLayout)
    open val searchHint: String = "Search"
    abstract fun searchText(): String
    abstract fun onSearch(q: String)
    override val pullToRefresh get() = false

    override fun build(parent: LinearLayout) {}

    override fun body(ctx: Context): View {
        val root = LinearLayout(ctx); root.orientation = LinearLayout.VERTICAL
        headerHolder = LinearLayout(ctx); headerHolder.orientation = LinearLayout.VERTICAL
        headerHolder.setPadding(ctx.dp(16), ctx.dp(4), ctx.dp(16), ctx.dp(4))
        root.addView(headerHolder, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        recycler = RecyclerView(ctx); recycler.layoutManager = LinearLayoutManager(ctx)
        recycler.clipToPadding = false; recycler.setPadding(ctx.dp(16), ctx.dp(4), ctx.dp(16), ctx.dp(24))
        adapter = RowAdapter(factories())
        recycler.adapter = adapter
        recycler.itemAnimator = null
        emptyHolder = LinearLayout(ctx); emptyHolder.orientation = LinearLayout.VERTICAL
        val sr = SwipeRefreshLayout(ctx)
        sr.setColorSchemeColors(ctx.c(R.color.kc_accent)); sr.setProgressBackgroundColorSchemeColor(ctx.c(R.color.kc_card))
        sr.setOnRefreshListener { Sync.refreshAll(ctx, true) { sr.isRefreshing = false } }
        val stack = android.widget.FrameLayout(ctx)
        stack.addView(recycler, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        stack.addView(emptyHolder, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        sr.addView(stack, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(sr, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return root
    }

    override fun onViewCreated(view: View, savedInstanceState: android.os.Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        onRenderBody()
    }

    /** The one search box, kept between redraws so typing is not interrupted. */
    protected fun ViewGroup.searchField() {
        val ctx = context
        val box = searchBox ?: EditText(ctx).also { e ->
            e.hint = searchHint; e.setSingleLine(); e.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            e.setTextColor(ctx.c(R.color.kc_text)); e.setHintTextColor(ctx.c(R.color.kc_dim)); e.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
            e.setCompoundDrawablesRelativeWithIntrinsicBounds(androidx.core.content.ContextCompat.getDrawable(ctx, R.drawable.ic_search)?.mutate()?.also { it.setTint(ctx.c(R.color.kc_dim)) }, null, null, null)
            e.compoundDrawablePadding = ctx.dp(8)
            e.setPadding(ctx.dp(12), 0, ctx.dp(12), 0); e.minHeight = ctx.dp(48)
            e.background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = ctx.dp(24).toFloat(); setColor(ctx.c(R.color.kc_card)); setStroke(ctx.dp(1), ctx.c(R.color.kc_stroke)) }
            e.setText(searchText())
            e.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    if (typing) return
                    typing = true
                    onSearch(s?.toString() ?: "")
                    onRenderBody()
                    typing = false
                }
            })
            searchBox = e
        }
        if (box.parent != this) {
            (box.parent as? ViewGroup)?.removeView(box)
            addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ctx.dp(48)).also { it.topMargin = ctx.dp(8); it.bottomMargin = ctx.dp(8) })
        }
        if (!typing && box.text.toString() != searchText()) {
            box.setText(searchText())
        }
    }

    override fun onRenderBody() {
        if (!::headerHolder.isInitialized) return
        if (!typing) {
            headerHolder.removeAllViews()
            header(headerHolder)
        }
        val list = rows()
        adapter.submitList(list)
        emptyHolder.removeAllViews()
        if (list.isEmpty()) emptyState(emptyHolder)
    }
}

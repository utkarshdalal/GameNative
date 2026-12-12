package app.gamenative.externaldisplay.gw2

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import app.gamenative.externaldisplay.ExternalOnScreenKeyboardView
import com.winlator.xserver.XServer

/**
 * The Wiki tab: the real wiki.guildwars2.com in a web view, with back / forward / home, a search
 * box typed with the pad's own keyboard (it never reaches the game), and quick links for where
 * you are in the game. Kept alive between tab switches so the page stays where you left it.
 */
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
class Gw2WikiPanel(
    context: Context,
    xServer: XServer,
    /** Quick links as (label, wiki page title). */
    private val quickLinks: () -> List<Pair<String, String>>,
) : LinearLayout(context) {
    private val d = resources.displayMetrics.density
    private var query = ""
    private val search: TextView
    private val quickRow = LinearLayout(context).apply { orientation = HORIZONTAL }
    private val web: WebView
    private val keyboard = ExternalOnScreenKeyboardView(context, xServer, keyHeightDp = 38)
    private var lastLinks: List<Pair<String, String>> = emptyList()

    init {
        orientation = VERTICAL

        val bar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        fun barButton(label: String, onClick: () -> Unit) = chip(label, GOLD_DIM, PARCHMENT, 15f, onClick).also {
            bar.addView(it, LayoutParams(dp(42), dp(38)).apply { marginEnd = dp(4) })
        }
        barButton("◀") { if (web.canGoBack()) web.goBack() }
        barButton("▶") { if (web.canGoForward()) web.goForward() }
        barButton("⌂") { web.loadUrl(HOME) }
        search = TextView(context).apply {
            setTextColor(MUTED)
            typeface = Typeface.SERIF
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, dp(10), 0)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.START
            background = frame(Color.rgb(15, 12, 8), GOLD_DIM, 6)
            text = "Search the wiki…"
            setOnClickListener { setTyping(keyboard.visibility != View.VISIBLE) }
        }
        bar.addView(search, LayoutParams(0, dp(38), 1f).apply { marginEnd = dp(4) })
        bar.addView(chip("Go", GOLD_DIM, PARCHMENT, 14f) { runSearch() }, LayoutParams(dp(50), dp(38)))
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        addView(
            HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                addView(quickRow)
            },
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) },
        )

        web = WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            settings.textZoom = 115
            webViewClient = object : WebViewClient() {
                // Keep wiki links inside the pad.
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = false
            }
            setBackgroundColor(Color.rgb(246, 241, 230))
            loadUrl(HOME)
        }
        addView(web, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(6) })

        keyboard.visibility = View.GONE
        keyboard.localInput = { key ->
            when (key) {
                is ExternalOnScreenKeyboardView.LocalKey.Text -> query += key.text
                ExternalOnScreenKeyboardView.LocalKey.Backspace -> query = query.dropLast(1)
                ExternalOnScreenKeyboardView.LocalKey.Enter -> runSearch()
                ExternalOnScreenKeyboardView.LocalKey.Escape -> setTyping(false)
            }
            showQuery()
        }
        addView(keyboard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        refreshQuickLinks()
    }

    /** Rebuild the quick links if what you're doing in game changed. */
    fun refreshQuickLinks() {
        val links = quickLinks()
        if (links == lastLinks) return
        lastLinks = links
        quickRow.removeAllViews()
        links.forEach { (label, page) ->
            quickRow.addView(
                chip(label, TEAL_BORDER, TEAL_TEXT, 12.5f) { open(page) }.apply { setPadding(dp(10), 0, dp(10), 0) },
                LayoutParams(LayoutParams.WRAP_CONTENT, dp(32)).apply { marginEnd = dp(5) },
            )
        }
    }

    fun open(page: String) {
        web.loadUrl("https://wiki.guildwars2.com/wiki/" + Uri.encode(page.replace(' ', '_'), "_()'"))
    }

    private fun runSearch() {
        val q = query.trim()
        if (q.isEmpty()) return
        // "go" jumps straight to a page whose title matches, otherwise shows search results.
        web.loadUrl("https://wiki.guildwars2.com/index.php?title=Special:Search&go=Go&search=" + Uri.encode(q))
        query = ""
        showQuery()
        setTyping(false)
    }

    private fun setTyping(on: Boolean) {
        keyboard.visibility = if (on) View.VISIBLE else View.GONE
        search.background = frame(Color.rgb(15, 12, 8), if (on) GOLD else GOLD_DIM, 6)
        showQuery()
    }

    private fun showQuery() {
        val typing = keyboard.visibility == View.VISIBLE
        search.text = when {
            query.isNotEmpty() -> query + if (typing) "▏" else ""
            typing -> "▏"
            else -> "Search the wiki…"
        }
        search.setTextColor(if (query.isNotEmpty() || typing) GOLD else MUTED)
    }

    private fun chip(label: String, border: Int, color: Int, sp: Float, onClick: () -> Unit) = TextView(context).apply {
        text = label
        setTextColor(color)
        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        gravity = Gravity.CENTER
        background = frame(Color.rgb(28, 25, 18), border, 6)
        setOnClickListener { onClick() }
    }

    private fun frame(fill: Int, stroke: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = radiusDp * d
        setStroke((1.5f * d).toInt(), stroke)
    }

    private fun dp(v: Int) = (v * d).toInt()

    /** Free the web view's memory when the pad closes. */
    fun destroy() {
        (parent as? ViewGroup)?.removeView(this)
        web.destroy()
    }

    companion object {
        private const val HOME = "https://wiki.guildwars2.com/wiki/Main_Page"
        private val GOLD = Color.rgb(201, 154, 62)
        private val GOLD_DIM = Color.rgb(107, 82, 48)
        private val PARCHMENT = Color.rgb(232, 220, 192)
        private val MUTED = Color.rgb(140, 122, 88)
        private val TEAL_BORDER = Color.rgb(61, 107, 96)
        private val TEAL_TEXT = Color.rgb(143, 209, 189)

        private val PROFESSIONS = mapOf(
            1 to "Guardian", 2 to "Warrior", 3 to "Engineer", 4 to "Ranger", 5 to "Thief",
            6 to "Elementalist", 7 to "Mesmer", 8 to "Necromancer", 9 to "Revenant",
        )
        private val MOUNTS = mapOf(
            1 to "Jackal", 2 to "Griffon", 3 to "Springer", 4 to "Skimmer", 5 to "Raptor",
            6 to "Roller Beetle", 7 to "Warclaw", 8 to "Skyscale", 9 to "Skiff", 10 to "Siege Turtle",
        )

        fun professionName(id: Int): String? = PROFESSIONS[id]
        fun mountName(index: Int): String? = MOUNTS[index]
    }
}

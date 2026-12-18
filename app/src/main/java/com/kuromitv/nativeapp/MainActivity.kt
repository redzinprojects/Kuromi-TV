package com.kuromitv.nativeapp

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.Window
import android.widget.*
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val catalogUrl = "https://raw.githubusercontent.com/redzinprojects/Kuromi-TV/main/channels.json"
    private val cacheName = "channels-cache"
    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val categories = linkedMapOf<String, MutableList<Channel>>()
    private var player: ExoPlayer? = null
    private var playerView: PlayerView? = null
    private var playerMode = false
    private var menuOpen = false
    private var current: Channel? = null
    private var menu: LinearLayout? = null
    private var unavailable: LinearLayout? = null
    private var firstCatalogButton: Button? = null
    private var firstMenuButton: Button? = null

    data class Channel(val id: String, val name: String, val streams: List<String>)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        window.statusBarColor = Color.rgb(30, 0, 8)
        window.navigationBarColor = Color.BLACK
        showStartup()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun isTv() = resources.configuration.smallestScreenWidthDp >= 600 || resources.displayMetrics.widthPixels / resources.displayMetrics.density >= 900
    private fun bg(color: Int, stroke: Int = 0, radius: Int = 12): GradientDrawable = GradientDrawable().apply {
        setColor(color); if (stroke > 0) setStroke(dp(stroke), Color.rgb(255, 55, 85)); cornerRadius = dp(radius).toFloat()
    }
    private fun text(value: String, size: Float, color: Int = Color.WHITE) = TextView(this).apply {
        text = value; textSize = size; setTextColor(color); gravity = Gravity.CENTER_VERTICAL
    }
    private fun button(label: String) = Button(this).apply {
        text = label; textSize = if (isTv()) 15f else 14f; isAllCaps = false; setTextColor(Color.WHITE)
        minHeight = dp(54); isFocusable = true; isFocusableInTouchMode = true; stateListAnimator = null
        setPadding(dp(8), 0, dp(8), 0)
        val normal = bg(Color.rgb(115, 8, 30), 1, 10); val focused = bg(Color.rgb(180, 20, 55), 2, 10)
        background = normal
        setOnFocusChangeListener { _, hasFocus -> background = if (hasFocus) focused else normal }
    }

    private fun showCatalog() {
        playerMode = false; menuOpen = false; playerView = null
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(34), dp(24), dp(34), dp(24)); setBackgroundColor(Color.rgb(30, 0, 8)) }
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(text("KUROMI TV", 30f, Color.rgb(255, 55, 85)), LinearLayout.LayoutParams(0, dp(62), 1f))
        val status = text("Atualizando catálogo…", 14f, Color.LTGRAY).apply { gravity = Gravity.CENTER }
        header.addView(status, LinearLayout.LayoutParams(dp(240), dp(54)))
        val refresh = button("Atualizar").apply { setOnClickListener { refreshCatalog(status) } }
        header.addView(refresh, LinearLayout.LayoutParams(dp(135), dp(54)))
        root.addView(header)
        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(14), 0, 0) }
        scroll.addView(content); root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        renderCatalog(content)
        firstCatalogButton?.requestFocus()
        loadCachedAndRefresh(content, status, false)
    }

    private fun showStartup() {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.rgb(30, 0, 8)) }
        val cover = ImageView(this).apply {
            setImageResource(com.kuromitv.nativeapp.R.drawable.kuromi_tv_cover)
            scaleType = ImageView.ScaleType.CENTER_CROP
            alpha = 0.82f
        }
        root.addView(cover, FrameLayout.LayoutParams(-1, -1))
        root.addView(View(this).apply { setBackgroundColor(Color.argb(105, 20, 0, 8)) }, FrameLayout.LayoutParams(-1, -1))
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(48), dp(36), dp(48), dp(36)); background = bg(Color.argb(222, 53, 3, 20), 1, 24)
        }
        val logo = ImageView(this).apply { setImageResource(com.kuromitv.nativeapp.R.drawable.icon_kuromi); scaleType = ImageView.ScaleType.CENTER_INSIDE }
        panel.addView(logo, LinearLayout.LayoutParams(dp(190), dp(190)))
        panel.addView(text("KUROMI TV", 34f, Color.rgb(255, 55, 85)).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, dp(58)))
        panel.addView(text("Seu entretenimento começa agora", 17f, Color.LTGRAY).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, dp(42)))
        val status = text("Carregando canais…", 14f, Color.LTGRAY).apply { gravity = Gravity.CENTER }
        panel.addView(status, LinearLayout.LayoutParams(-1, dp(48)))
        root.addView(panel, FrameLayout.LayoutParams(minOf(dp(560), resources.displayMetrics.widthPixels - dp(64)), -2, Gravity.CENTER))
        setContentView(root)
        loadCachedAndRefresh(null, status, true)
    }

    private fun loadCachedAndRefresh(content: LinearLayout?, status: TextView, autoOpen: Boolean) {
        val cached = getPreferences(MODE_PRIVATE).getString(cacheName, null)
        if (!cached.isNullOrBlank()) runCatching {
            parseCatalog(cached); content?.let { renderCatalog(it) }; status.text = if (autoOpen) "Atualizando catálogo online…" else "Catálogo em cache"
        }
        refreshCatalog(status, content, autoOpen)
    }

    private fun refreshCatalog(status: TextView, content: LinearLayout? = null, autoOpen: Boolean = false) {
        status.text = "Atualizando catálogo…"
        executor.execute {
            try {
                val json = fetch(catalogUrl)
                parseCatalog(json)
                getPreferences(MODE_PRIVATE).edit().putString(cacheName, json).apply()
                main.post {
                    content?.let { renderCatalog(it) }
                    if (autoOpen && !playerMode && categories.isNotEmpty()) openPlayer(categories.values.first().first())
                    status.text = "${channelCount()} canais atualizados"
                }
            } catch (_: Exception) {
                main.post {
                    if (autoOpen && !playerMode && categories.isNotEmpty()) openPlayer(categories.values.first().first())
                    status.text = if (categories.isEmpty()) "Catálogo indisponível" else "Modo offline · cache local"
                }
            }
        }
    }

    private fun renderCatalog(content: LinearLayout) {
        content.removeAllViews(); firstCatalogButton = null
        if (categories.isEmpty()) {
            content.addView(text("Nenhum canal disponível no momento.\nTente atualizar novamente.", 20f, Color.LTGRAY), LinearLayout.LayoutParams(-1, dp(140)))
            return
        }
        val columns = if (isTv()) 5 else 2
        categories.forEach { (category, channels) ->
            val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(10), dp(16), dp(16)); background = bg(Color.rgb(55, 4, 18), 1, 14) }
            card.addView(text(category.replaceFirstChar { it.uppercase() }, 21f, Color.WHITE), LinearLayout.LayoutParams(-1, dp(48)))
            val grid = GridLayout(this).apply { columnCount = columns; useDefaultMargins = false }
            channels.forEach { channel ->
                val b = button(channel.name)
                b.setOnClickListener { openPlayer(channel) }
                if (firstCatalogButton == null) firstCatalogButton = b
                val lp = GridLayout.LayoutParams().apply { width = 0; height = dp(62); columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f); setMargins(dp(5), dp(5), dp(5), dp(5)) }
                grid.addView(b, lp)
            }
            card.addView(grid, LinearLayout.LayoutParams(-1, -2))
            val outer = LinearLayout.LayoutParams(-1, -2); outer.bottomMargin = dp(16); content.addView(card, outer)
        }
    }

    private fun openPlayer(channel: Channel) {
        current = channel; playerMode = true; menuOpen = false
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        playerView = PlayerView(this).apply { useController = true; setBackgroundColor(Color.BLACK); isFocusable = true; isFocusableInTouchMode = true }
        root.addView(playerView, FrameLayout.LayoutParams(-1, -1))
        menu = buildMenu(root)
        root.addView(menu, FrameLayout.LayoutParams(dp(470), -1, Gravity.START))
        menu?.visibility = View.GONE
        unavailable = buildUnavailable(root)
        root.addView(unavailable, FrameLayout.LayoutParams(-1, -1)); unavailable?.visibility = View.GONE
        setContentView(root)
        playCurrent(); playerView?.requestFocus()
    }

    private fun buildMenu(root: FrameLayout): LinearLayout {
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(22), dp(18), dp(18)); setBackgroundColor(Color.argb(248, 48, 0, 18)) }
        panel.addView(text("CANAIS", 25f, Color.rgb(255, 55, 85)), LinearLayout.LayoutParams(-1, dp(52)))
        panel.addView(text("OK abre · Voltar fecha", 14f, Color.LTGRAY), LinearLayout.LayoutParams(-1, dp(36)))
        val scroll = ScrollView(this); val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }; scroll.addView(list); panel.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        categories.forEach { (category, channels) ->
            list.addView(text(category.replaceFirstChar { it.uppercase() }, 17f, Color.rgb(255, 110, 130)), LinearLayout.LayoutParams(-1, dp(40)))
            channels.forEach { channel ->
                val b = button(channel.name).apply { setOnClickListener { current = channel; closeMenu(); playCurrent() } }
                if (firstMenuButton == null) firstMenuButton = b
                list.addView(b, LinearLayout.LayoutParams(-1, dp(58)))
            }
        }
        return panel
    }

    private fun buildUnavailable(root: FrameLayout): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(35), dp(30), dp(35), dp(30)); setBackgroundColor(Color.argb(245, 35, 0, 12))
        val card = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(38), dp(30), dp(38), dp(30)); background = bg(Color.rgb(75, 5, 25), 2, 18) }
        card.addView(text("CANAL INDISPONÍVEL", 25f, Color.WHITE), LinearLayout.LayoutParams(-1, dp(58)))
        card.addView(text("Este canal não está disponível agora.\nEscolha outro canal ou tente novamente.", 17f, Color.LTGRAY).apply { gravity = Gravity.CENTER; textAlignment = View.TEXT_ALIGNMENT_CENTER }, LinearLayout.LayoutParams(-1, dp(92)))
        val retry = button("Tentar novamente").apply { id = android.R.id.button1; setOnClickListener { hideUnavailable(); playCurrent() } }
        card.addView(retry, LinearLayout.LayoutParams(-1, dp(58)))
        card.addView(button("Abrir lista de canais").apply { setOnClickListener { hideUnavailable(); openMenu() } }, LinearLayout.LayoutParams(-1, dp(58)))
        addView(card, LinearLayout.LayoutParams(minOf(dp(620), resources.displayMetrics.widthPixels - dp(44)), -2))
    }

    private fun playCurrent() {
        val channel = current ?: return
        val view = playerView ?: return
        try {
            player?.release()
            player = ExoPlayer.Builder(this).build().also { exo ->
                view.player = exo
                exo.addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) { showUnavailable() }
                    override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_READY) hideUnavailable() }
                })
                val media = channel.streams.firstOrNull()?.let { MediaItem.fromUri(it) }
                if (media == null) { showUnavailable(); return } else exo.setMediaItem(media)
                exo.prepare(); exo.playWhenReady = true
            }
        } catch (_: Throwable) {
            showUnavailable()
        }
    }

    private fun openMenu() { menuOpen = true; menu?.visibility = View.VISIBLE; firstMenuButton?.requestFocus() }
    private fun closeMenu() { menuOpen = false; menu?.visibility = View.GONE; playerView?.requestFocus() }
    private fun showUnavailable() { unavailable?.visibility = View.VISIBLE; unavailable?.bringToFront(); unavailable?.findViewById<Button>(android.R.id.button1)?.requestFocus() }
    private fun hideUnavailable() { unavailable?.visibility = View.GONE; playerView?.requestFocus() }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (playerMode && event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_GUIDE, KeyEvent.KEYCODE_INFO -> { if (menuOpen) closeMenu() else openMenu(); return true }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> { if (!menuOpen) { openMenu(); return true } }
                KeyEvent.KEYCODE_BACK -> { if (menuOpen) { closeMenu(); return true }; if (unavailable?.visibility == View.VISIBLE) { hideUnavailable(); return true } }
                KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_MEDIA_NEXT -> { stepChannel(1); return true }
                KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { stepChannel(-1); return true }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onBackPressed() {
        if (playerMode) { if (menuOpen) closeMenu() else { player?.release(); player = null; window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE; showCatalog() } } else super.onBackPressed()
    }

    private fun stepChannel(step: Int) {
        val all = categories.values.flatten(); val index = all.indexOfFirst { it.id == current?.id }.let { if (it < 0) 0 else it }
        if (all.isNotEmpty()) { current = all[(index + step + all.size) % all.size]; playCurrent() }
    }

    private fun parseCatalog(raw: String) {
        val next = linkedMapOf<String, MutableList<Channel>>()
        val array = JSONObject(raw).optJSONArray("channels") ?: return
        for (i in 0 until array.length()) {
            val item = array.getJSONObject(i); val streams = mutableListOf<String>(); val rawStreams = item.optJSONArray("streams")
            if (rawStreams != null) for (j in 0 until rawStreams.length()) rawStreams.getJSONObject(j).optString("url").takeIf { it.startsWith("http://") || it.startsWith("https://") }?.let(streams::add)
            if (streams.isEmpty()) continue
            val category = item.optJSONArray("categories")?.optString(0)?.ifBlank { "Outros" } ?: "Outros"
            next.getOrPut(category) { mutableListOf() }.add(Channel(item.optString("id"), item.optString("name", item.optString("id")), streams))
        }
        categories.clear(); categories.putAll(next)
    }

    private fun channelCount() = categories.values.sumOf { it.size }
    private fun fetch(address: String): String { val connection = URL(address).openConnection() as HttpURLConnection; connection.connectTimeout = 15_000; connection.readTimeout = 20_000; connection.setRequestProperty("Cache-Control", "no-cache"); return connection.inputStream.bufferedReader().use { it.readText() }.also { connection.disconnect() } }

    override fun onDestroy() { player?.release(); executor.shutdownNow(); super.onDestroy() }
}

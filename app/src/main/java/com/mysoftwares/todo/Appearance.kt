package com.mysoftwares.todo

import android.app.Activity
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.appbar.MaterialToolbar
import androidx.appcompat.app.AppCompatDelegate
import com.google.android.material.color.DynamicColors

/** User-selectable look: theme mode, accent colour, list style and text size. */
object Appearance {
    private const val PREFS = "appearance"

    enum class Mode(private val labelRes: Int, val night: Int) {
        SYSTEM(R.string.mode_system, AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM),
        LIGHT(R.string.mode_light, AppCompatDelegate.MODE_NIGHT_NO),
        DARK(R.string.mode_dark, AppCompatDelegate.MODE_NIGHT_YES);

        val label: String get() = Res.s(labelRes)
    }

    enum class Accent(private val labelRes: Int, val colorRes: Int, val overlay: Int) {
        BLUE(R.string.acc_blue, R.color.accent_blue, R.style.ThemeOverlay_Accent_Blue),
        GREEN(R.string.acc_green, R.color.accent_green, R.style.ThemeOverlay_Accent_Green),
        PURPLE(R.string.acc_purple, R.color.accent_purple, R.style.ThemeOverlay_Accent_Purple),
        ORANGE(R.string.acc_orange, R.color.accent_orange, R.style.ThemeOverlay_Accent_Orange),
        TEAL(R.string.acc_teal, R.color.accent_teal, R.style.ThemeOverlay_Accent_Teal),
        PINK(R.string.acc_pink, R.color.accent_pink, R.style.ThemeOverlay_Accent_Pink),
        /** Material You: colours taken from the wallpaper (Android 12+). */
        WALLPAPER(R.string.acc_wallpaper, R.color.accent_blue, R.style.ThemeOverlay_Accent_Blue);

        val label: String get() = Res.s(labelRes)
    }

    /**
     * COMPACT = "Calm list" (default): tick | task | time. TIME = "Time first": time | task | tick.
     * CARDS = separate rounded cards; COLOR = colour cards.
     */
    enum class ListStyle(private val labelRes: Int) {
        CARDS(R.string.ui_cards), COMPACT(R.string.ui_grouped), COLOR(R.string.ui_color_cards), TIME(R.string.ui_time_first);

        /** Tasks of a section are joined in one rounded list. */
        val grouped get() = this == COMPACT || this == TIME

        val label: String get() = Res.s(labelRes)
    }

    /** Changes every time a setting changes, so open screens know to redraw. */
    @Volatile var stamp = 0
        private set

    private fun prefs(c: Context) = try {
        c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    } catch (_: Exception) { null } // not available before first unlock

    fun mode(c: Context) = prefs(c)?.getString("mode", null)?.let { runCatching { Mode.valueOf(it) }.getOrNull() } ?: Mode.SYSTEM
    fun accent(c: Context) = prefs(c)?.getString("accent", null)?.let { runCatching { Accent.valueOf(it) }.getOrNull() } ?: Accent.BLUE
    fun listStyle(c: Context) = prefs(c)?.getString("list", null)?.let { runCatching { ListStyle.valueOf(it) }.getOrNull() } ?: ListStyle.COMPACT
    fun largeText(c: Context) = prefs(c)?.getBoolean("large_text", false) ?: false

    fun setMode(c: Context, m: Mode) { save(c) { putString("mode", m.name) }; AppCompatDelegate.setDefaultNightMode(m.night) }
    fun setAccent(c: Context, a: Accent) = save(c) { putString("accent", a.name) }
    fun setListStyle(c: Context, s: ListStyle) { save(c) { putString("list", s.name) }; TaskWidget.refresh(c) }
    fun setLargeText(c: Context, on: Boolean) = save(c) { putBoolean("large_text", on) }

    private fun save(c: Context, block: android.content.SharedPreferences.Editor.() -> Unit) {
        prefs(c)?.edit()?.apply(block)?.apply()
        stamp++
    }

    val wallpaperSupported get() = Build.VERSION.SDK_INT >= 31 && DynamicColors.isDynamicColorAvailable()

    /** Call once at app start. */
    /** Settings were replaced (backup restore): apply them and let open screens redraw. */
    fun reload(c: Context) {
        stamp++
        android.os.Handler(android.os.Looper.getMainLooper()).post { init(c) }
    }

    fun init(c: Context) = AppCompatDelegate.setDefaultNightMode(mode(c).night)

    /** Call in each activity before super.onCreate(). */
    fun applyTo(a: Activity) {
        val accent = accent(a)
        if (accent == Accent.WALLPAPER && wallpaperSupported) DynamicColors.applyToActivityIfAvailable(a)
        else a.theme.applyStyle(accent.overlay, true)
        if (largeText(a)) a.theme.applyStyle(R.style.ThemeOverlay_TextLarge, true)
    }
}

/** All screens extend this so the chosen look is applied and refreshed after changes. */
open class BaseActivity : AppCompatActivity() {
    private var appliedStamp = -1

    /** Screens with their own header (main list, alarm) turn this off. */
    protected open val wrapWithToolbar = true
    protected var toolbar: MaterialToolbar? = null

    /** Screens behind the app lock (e.g. a task opened from the widget). */
    protected open val lockable = true
    private var lockPromptOpen = false

    /** Puts an iOS-style navigation bar (centred title, ‹ back) above the screen's layout. */
    override fun setContentView(layoutResID: Int) {
        if (!wrapWithToolbar) { super.setContentView(layoutResID); return }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = MaterialToolbar(this)
        root.addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(
            View(this).apply { setBackgroundColor(ContextCompat.getColor(context, R.color.ios_separator)) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (resources.displayMetrics.density * 0.6f).toInt().coerceAtLeast(1))
        )
        val content = layoutInflater.inflate(layoutResID, root, false)
        root.addView(content, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        super.setContentView(root)
        setSupportActionBar(bar)
        toolbar = bar
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Appearance.applyTo(this)
        appliedStamp = Appearance.stamp
        super.onCreate(savedInstanceState)
    }

    /** Date and time pickers whose answer this screen can still receive after it was rebuilt (screen turned). */
    protected open val keptPickers: Set<String> = emptySet()

    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        // Any other picker would stay open with an OK button that does nothing: close it.
        if (savedInstanceState != null) supportFragmentManager.fragments
            .filter { it is androidx.fragment.app.DialogFragment && it.tag != null && it.tag !in keptPickers }
            .forEach { (it as androidx.fragment.app.DialogFragment).dismissAllowingStateLoss() }
    }

    override fun onResume() {
        super.onResume()
        if (appliedStamp != Appearance.stamp) recreate()
        if (lockable && !lockPromptOpen && AppLock.needsUnlock(this)) {
            lockPromptOpen = true
            window.decorView.alpha = 0f // hide the task while asking
            AppLock.prompt(this, onSuccess = {
                lockPromptOpen = false
                window.decorView.animate().alpha(1f).setDuration(150).start()
            }, onCancel = { lockPromptOpen = false; finish() })
        }
    }
}

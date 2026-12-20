package com.mhr1453.plus

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.Window
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import com.lagradost.cloudstream3.MainAPI

/**
 * Eklenti ayarlari: kaynaklarin sirasi ve acik/kapali durumu.
 * Ayar tusu uygulamada eklenti kartindaki disli simgesidir.
 */
object MhrSettings {
    private const val PREFS = "mhr1453_settings"
    private const val KEY_ORDER = "source_order"
    private const val KEY_OFF = "source_off"

    private const val COLOR_BG = 0xFF1B1D21.toInt()
    private const val COLOR_CARD = 0xFF262A30.toInt()
    private const val COLOR_CARD_OFF = 0xFF202327.toInt()
    private const val COLOR_ACCENT = 0xFF6C7BFF.toInt()
    private const val COLOR_TEXT = 0xFFECEDEF.toInt()
    private const val COLOR_MUTED = 0xFF8A9099.toInt()

    private val titles: Map<String, String> = linkedMapOf(
        "powersinema" to "PowerSinema",
        "superfilmizle" to "SuperFilmIzle",
        "jetfilmizle" to "JetFilmIzle",
        "hdfilmdelisi" to "HDFilmDelisi",
        "fullhdfilmizlesene" to "FullHDFilmizlesene",
        "filmmodu" to "Filmmodu",
        "filmizlebaba" to "FilmIzleBaba",
        "dizi89" to "Dizi89",
        "filmizyon" to "FilmIzyon",
        "dizitivi" to "Dizitivi"
    )

    private val factories: Map<String, () -> MainAPI> = mapOf(
        "powersinema" to { PowerSinemaProvider() },
        "superfilmizle" to { SuperFilmIzleProvider() },
        "jetfilmizle" to { JetFilmIzleProvider() },
        "hdfilmdelisi" to { HDFilmDelisiProvider() },
        "fullhdfilmizlesene" to { FullHDFilmizleseneProvider() },
        "filmmodu" to { FilmmoduProvider() },
        "filmizlebaba" to { FilmIzleBabaProvider() },
        "dizi89" to { Dizi89Provider() },
        "filmizyon" to { FilmizyonProvider() },
        "dizitivi" to { DizitiviProvider() }
    )

    val allIds: List<String> = titles.keys.toList()

    /** Bir kaynağın açık olup olmadığı. */
    fun isOpen(id: String): Boolean = !off.contains(id)

    private var context: Context? = null
    private var order: List<String> = allIds
    private var off: Set<String> = emptySet()

    /** Eklenti yuklenirken cagrilir; ayarlari okur. */
    fun init(ctx: Context) {
        context = ctx.applicationContext ?: ctx
        val p = context!!.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        val ids = ArrayList<String>()
        for (id in (p.getString(KEY_ORDER, "") ?: "").split(",")) {
            if (id.isNotBlank() && titles.containsKey(id) && !ids.contains(id)) ids.add(id)
        }
        for (id in allIds) if (!ids.contains(id)) ids.add(id)
        order = ids

        val savedOff = p.getStringSet(KEY_OFF, emptySet()) ?: emptySet()
        val set = HashSet<String>()
        for (id in savedOff) if (titles.containsKey(id)) set.add(id)
        off = set
    }

    /** Acik kaynaklar, kullanicinin sirasina gore. */
    fun providers(): List<MainAPI> {
        val open = order.filter { !off.contains(it) }
        val list = ArrayList<MainAPI>()
        for (id in open) {
            val make = factories[id] ?: continue
            try {
                list.add(make())
            } catch (_: Exception) {
            }
        }
        return list
    }

    /** Ayar ekrani: kaynaklari ac/kapat, sirayi degistir, kaydet. */
    fun showDialog(ctx: Context) {
        val app = context ?: ctx
        if (order.isEmpty()) init(app)

        val density = app.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        fun rounded(color: Int, radius: Int): GradientDrawable =
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(color)
                cornerRadius = dp(radius).toFloat()
            }

        val work = order.toMutableList()
        val offWork = off.toHashSet()

        val dialog = Dialog(ctx)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val root = LinearLayout(app).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(COLOR_BG, 22)
            setPadding(dp(18), dp(18), dp(18), dp(12))
        }

        val title = TextView(app).apply {
            text = "Kaynaklar"
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setTextColor(COLOR_TEXT)
        }
        val subtitle = TextView(app).apply {
            text = "Yukarıdan aşağıya denenir."
            textSize = 13f
            setTextColor(COLOR_MUTED)
            setPadding(0, dp(2), 0, dp(10))
        }
        val counter = TextView(app).apply {
            textSize = 12f
            setTextColor(COLOR_ACCENT)
            setPadding(0, 0, 0, dp(10))
        }
        root.addView(title)
        root.addView(subtitle)
        root.addView(counter)

        val list = LinearLayout(app).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(app).apply {
            addView(list)
            isVerticalScrollBarEnabled = false
        }
        root.addView(scroll)

        val footer = LinearLayout(app).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        root.addView(footer)

        var render: () -> Unit = {}

        fun textButton(label: String, color: Int, filled: Boolean, onClick: () -> Unit): TextView {
            val b = TextView(app).apply {
                text = label
                textSize = 15f
                gravity = Gravity.CENTER
                setTextColor(color)
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(18), dp(10), dp(18), dp(10))
                background = if (filled) rounded(COLOR_ACCENT, 14) else null
                isClickable = true
                setOnClickListener { onClick() }
            }
            return b
        }

        fun arrow(label: String, index: Int, delta: Int): TextView {
            val to = index + delta
            val enabled = to in work.indices
            return TextView(app).apply {
                text = label
                textSize = 17f
                gravity = Gravity.CENTER
                setTextColor(COLOR_TEXT)
                alpha = if (enabled) 1f else 0.22f
                background = rounded(0xFF313640.toInt(), 10)
                layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply {
                    marginStart = dp(6)
                }
                isEnabled = enabled
                isClickable = enabled
                setOnClickListener {
                    if (to in work.indices) {
                        work.add(to, work.removeAt(index))
                        render()
                    }
                }
            }
        }

        render = {
            list.removeAllViews()
            footer.removeAllViews()

            counter.text = "${titles.size - offWork.size} / ${titles.size} kaynak açık"

            for (i in work.indices) {
                val id = work[i]
                val isOn = !offWork.contains(id)
                val row = LinearLayout(app).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = rounded(if (isOn) COLOR_CARD else COLOR_CARD_OFF, 14)
                    setPadding(dp(12), dp(6), dp(10), dp(6))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(8) }
                }

                val num = TextView(app).apply {
                    text = (i + 1).toString()
                    textSize = 13f
                    gravity = Gravity.CENTER
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(if (isOn) COLOR_ACCENT else COLOR_MUTED)
                    background = rounded(if (isOn) 0xFF2E3450.toInt() else 0xFF2A2D33.toInt(), 9)
                    layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply {
                        marginEnd = dp(10)
                    }
                }
                row.addView(num)

                val name = TextView(app).apply {
                    text = titles[id] ?: id
                    textSize = 15f
                    setTextColor(if (isOn) COLOR_TEXT else COLOR_MUTED)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    isClickable = true
                    setOnClickListener {
                        val sw = it.tag as? Switch
                        sw?.toggle()
                    }
                }
                val sw = Switch(app).apply {
                    isChecked = isOn
                    tag = name
                    setOnCheckedChangeListener { _, checked ->
                        if (checked) offWork.remove(id) else offWork.add(id)
                        render()
                    }
                }
                name.tag = sw
                row.addView(name)
                row.addView(arrow("↑", i, -1))
                row.addView(arrow("↓", i, 1))
                row.addView(sw.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = dp(8) }
                })
                list.addView(row)
            }

            val reset = textButton("Sıfırla", COLOR_MUTED, false) {
                work.clear()
                work.addAll(allIds)
                offWork.clear()
                render()
            }
            footer.addView(reset, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

            fun persist(ids: List<String>, disabled: Set<String>) {
                order = ids
                off = disabled
                val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                p.edit()
                    .putString(KEY_ORDER, ids.joinToString(","))
                    .putStringSet(KEY_OFF, HashSet(disabled))
                    .apply()
            }

            val save = textButton("Kaydet", Color.WHITE, true) {
                persist(work.toList(), offWork.toSet())
                dialog.dismiss()
            }
            footer.addView(save)
            val cancel = textButton("Vazgeç", COLOR_MUTED, false) { dialog.dismiss() }
            footer.addView(cancel)
        }
        render()

        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val w = (app.resources.displayMetrics.widthPixels - dp(28)).coerceAtLeast(dp(240))
            setLayout(w, WindowManager.LayoutParams.WRAP_CONTENT)
        }
        dialog.setOnShowListener {
            val lp = dialog.window?.attributes
            if (lp != null) {
                lp.width = (app.resources.displayMetrics.widthPixels - dp(28)).coerceAtLeast(dp(240))
                lp.height = WindowManager.LayoutParams.WRAP_CONTENT
                dialog.window?.attributes = lp
            }
        }
        dialog.show()
    }
}

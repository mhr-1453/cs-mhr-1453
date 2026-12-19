package com.mhr1453.plus

import android.app.AlertDialog
import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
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

    private val titles: Map<String, String> = linkedMapOf(
        "powersinema" to "PowerSinema",
        "superfilmizle" to "SuperFilmIzle",
        "jetfilmizle" to "JetFilmIzle",
        "hdfilmdelisi" to "HDFilmDelisi",
        "fullhdfilmizlesene" to "FullHDFilmizlesene",
        "filmmodu" to "Filmmodu",
        "filmizlebaba" to "FilmIzleBaba",
        "dizi89" to "Dizi89",
        "filmizyon" to "FilmIzyon"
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
        "filmizyon" to { FilmizyonProvider() }
    )

    val allIds: List<String> = titles.keys.toList()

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

    /** Ayar ekrani: kaynaklari isaretle, yukari/asagi tasi, kaydet. */
    fun showDialog(ctx: Context) {
        val app = context ?: ctx
        if (order.isEmpty()) init(app)

        val density = app.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val work = order.toMutableList()
        val offWork = off.toHashSet()

        val box = LinearLayout(app).apply { orientation = LinearLayout.VERTICAL }
        val hint = TextView(app).apply {
            text = "Sıra yukarıdan aşağıya denenir. İşareti kaldırılan kaynak kullanılmaz."
            textSize = 13f
            setPadding(dp(4), dp(8), dp(4), dp(10))
        }
        val list = LinearLayout(app).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(app).apply {
            addView(list)
            setPadding(dp(16), 0, dp(16), 0)
        }
        box.addView(hint)
        box.addView(scroll)

        var render: () -> Unit = {}

        fun arrow(label: String, index: Int, delta: Int): View {
            val b = Button(app)
            b.text = label
            b.textSize = 13f
            b.minWidth = 0
            b.minimumWidth = 0
            b.setPadding(dp(10), 0, dp(10), 0)
            val to = index + delta
            b.isEnabled = to in work.indices
            b.setOnClickListener {
                if (to in work.indices) {
                    work.add(to, work.removeAt(index))
                    render()
                }
            }
            return b
        }

        render = {
            list.removeAllViews()
            for (i in work.indices) {
                val id = work[i]
                val row = LinearLayout(app).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val box2 = CheckBox(app).apply {
                    text = titles[id] ?: id
                    textSize = 15f
                    isChecked = !offWork.contains(id)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    setOnCheckedChangeListener { _, checked ->
                        if (checked) offWork.remove(id) else offWork.add(id)
                    }
                }
                row.addView(box2)
                row.addView(arrow("▲", i, -1))
                row.addView(arrow("▼", i, 1))
                list.addView(row)
            }
        }
        render()

        fun persist(ids: List<String>, disabled: Set<String>) {
            order = ids
            off = disabled
            val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            p.edit()
                .putString(KEY_ORDER, ids.joinToString(","))
                .putStringSet(KEY_OFF, HashSet(disabled))
                .apply()
        }

        AlertDialog.Builder(ctx)
            .setTitle("mhr1453+ · Kaynaklar")
            .setView(box)
            .setPositiveButton("Kaydet") { d, _ ->
                persist(work.toList(), offWork.toSet())
                d.dismiss()
            }
            .setNeutralButton("Sıfırla") { d, _ ->
                persist(allIds, emptySet())
                d.dismiss()
            }
            .setNegativeButton("Vazgeç") { d, _ -> d.dismiss() }
            .show()
    }
}

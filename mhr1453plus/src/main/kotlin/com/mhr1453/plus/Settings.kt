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

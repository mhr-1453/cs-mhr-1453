package com.mhr1453.plus

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class MhrPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(PowerSinemaProvider())
        registerMainAPI(SuperFilmIzleProvider())
        registerMainAPI(JetFilmIzleProvider())
        registerMainAPI(HDFilmDelisiProvider())
        registerMainAPI(FullHDFilmizleseneProvider())
    }
}

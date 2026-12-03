package com.turbotrader.app

import android.content.Context

internal object FusionBrokerAliasSettings {
    private fun preferences(context: Context) =
        context.getSharedPreferences("fusion_broker_tickers", Context.MODE_PRIVATE)

    fun load(context: Context): Map<String, String> {
        val stored = preferences(context).all
        return FusionScreenClassifier.DEFAULT_SYMBOLS.mapNotNull { base ->
            (stored[base] as? String)?.let { base to it }
        }.toMap()
    }

    fun save(context: Context, aliases: Map<String, String>): Boolean {
        if (FusionBrokerMapping.startMapping(aliases) == null) return false
        val editor = preferences(context).edit()
        for (base in FusionScreenClassifier.DEFAULT_SYMBOLS) {
            val ticker = aliases[base]
            if (ticker == null) editor.remove(base) else editor.putString(base, ticker)
        }
        editor.apply()
        return true
    }
}

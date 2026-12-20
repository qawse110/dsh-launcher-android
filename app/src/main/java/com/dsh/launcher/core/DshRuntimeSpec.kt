package com.dsh.launcher.core

import android.content.Context
import org.json.JSONObject

/** 单一版本源：由 APK asset dsh-runtime.json 提供，避免 Kotlin/JS 各自漂移。 */
object DshRuntimeSpec {
    data class Spec(val dshVersion: String, val nodeVersion: String, val nodeEngine: String, val adapterRevision: Int)

    @Volatile private var cached: Spec? = null

    fun get(ctx: Context): Spec = cached ?: synchronized(this) {
        cached ?: ctx.assets.open("dsh-runtime.json").bufferedReader().use { r ->
            val o = JSONObject(r.readText())
            Spec(o.getString("dshVersion"), o.getString("nodeVersion"), o.getString("nodeEngine"), o.getInt("adapterRevision"))
        }.also { cached = it }
    }
}

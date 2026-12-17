package com.zuoti.app

import android.content.Context

@Suppress("UNUSED_PARAMETER")
internal object Analytics {
    fun initialize(context: Context) = Unit
    fun screen(name: String) = Unit
    fun event(name: String, vararg params: Pair<String, String>) = Unit
}

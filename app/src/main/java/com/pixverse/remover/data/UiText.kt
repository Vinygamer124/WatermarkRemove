package com.pixverse.remover.data

import android.content.Context
import androidx.annotation.StringRes

/** Text resolved at display time, so it follows the in-app language. */
sealed class UiText {
    class Res(@StringRes val id: Int, val args: List<Any> = emptyList()) : UiText()
    class Raw(val s: String) : UiText()

    fun get(ctx: Context): String = when (this) {
        is Res -> if (args.isEmpty()) ctx.getString(id) else ctx.getString(id, *args.toTypedArray())
        is Raw -> s
    }

    companion object {
        fun res(@StringRes id: Int, vararg args: Any): UiText = Res(id, args.toList())
        fun raw(s: String): UiText = Raw(s)
    }
}

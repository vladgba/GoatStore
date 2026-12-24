package x.vladgba.goatstore.core

import android.content.Context

/** Application context for sources and core code; set in GoatStoreApp.onCreate. */
object AppContext {
    lateinit var ctx: Context
    /** True while MainActivity is resumed; used to wait for external share sheets to close. */
    @Volatile var foreground: Boolean = false
    val isSet: Boolean get() = ::ctx.isInitialized
}

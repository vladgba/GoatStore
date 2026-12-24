package x.vladgba.goatstore.core.sources

import x.vladgba.goatstore.core.AppSource

/** Sources of batch A, registered in SourceProvider. */
val batchASources: List<() -> AppSource> = listOf(
    { SourceHut() }, { SourceForge() }, { Jenkins() }, { ItchIO() }, { TelegramApp() },
    { NeutronCode() }, { LiteAPKs() }, { Apk4Free() }, { RockMods() }, { Farsroid() },
)

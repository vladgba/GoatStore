package x.vladgba.goatstore.core.sources

import x.vladgba.goatstore.core.AppSource

/** Sources of batch B, registered in SourceProvider. */
val batchBSources: List<() -> AppSource> = listOf(
    { APKPure() }, { Aptoide() }, { Uptodown() }, { APKMirror() }, { CoolApk() },
)

package x.vladgba.goatstore.core.sources

import x.vladgba.goatstore.core.AppSource

/** Sources of batch C, registered in SourceProvider. */
val batchCSources: List<() -> AppSource> = listOf(
    { HuaweiAppGallery() }, { Tencent() }, { VivoAppStore() }, { RuStore() }, { SamsungGalaxyStore() },
)

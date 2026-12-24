package x.vladgba.goatstore.core.sources

import x.vladgba.goatstore.core.AppSource

/** Sources of batch D, registered in SourceProvider. */
val batchDSources: List<() -> AppSource> = listOf(
    { APKCombo() }, { Bitbucket() }, { Gitea() }, { Mullvad() }, { OpenAPK() }, { Signal() },
    { VLC() }, { WhatsAppApp() }, { GooglePlay() }, { XdaDevelopers() },
)

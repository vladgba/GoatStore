package x.vladgba.goatstore.core.sources

import x.vladgba.goatstore.core.AppSource
import x.vladgba.goatstore.core.MassAppUrlSource

/** Core sources, matched first. */
val coreSources: List<() -> AppSource> = listOf(
    { GitHub() }, { GitLab() }, { Codeberg() }, { FDroid() }, { FDroidRepo() }, { IzzyOnDroid() },
)

/** Catch-alls, must stay last (DirectAPKLink before HTML). */
val fallbackSources: List<() -> AppSource> = listOf({ DirectAPKLink() }, { HTML() })

val massUrlSourcesList: List<MassAppUrlSource> = listOf(GitHubStars(), GitHubPersonalRepos())

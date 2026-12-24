package x.vladgba.goatstore.model

data class FDroidRepo(
    val id: String,
    val name: String,
    val baseUrl: String,
    val enabled: Boolean = true,
)

data class StoreAppItem(
    val packageName: String,
    val name: String,
    val summary: String,
    val description: String,
    val categories: List<String>,
    val iconUrl: String,
    val latestVersion: String,
    val versionCode: Long,
    val apkUrl: String,
    val apkSizeBytes: Long = -1L,
    val repoName: String,
    val sourceUrl: String,
    val offerType: Int = 1,
    val added: Long = 0L,
    val lastUpdated: Long = 0L,
)


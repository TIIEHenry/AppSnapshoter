package tiiehenry.android.app.snapshot.repository

/**
 * 锁内按 ID 取仍登记的分组。不在登记表或尚未装入 [loadedIds] 时返回 null，
 * 调用方不得现建实例，以免 MMKV 缺路径时回退成全局根。
 */
internal fun registeredGroupId(
    groupId: String,
    registeredIds: Collection<String>,
    loadedIds: Collection<String>,
): String? = if (groupId in registeredIds && groupId in loadedIds) groupId else null

/**
 * 分组集还须在 MMKV 里存有非空 rootPath。[hasStoredRootPath] 为假时不得把路径当全局根使用。
 */
internal fun registeredSetId(
    setId: String,
    registeredIds: Collection<String>,
    loadedIds: Collection<String>,
    hasStoredRootPath: Boolean,
): String? =
    if (setId in registeredIds && setId in loadedIds && hasStoredRootPath) setId else null

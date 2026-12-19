package com.alroy.pointify.community

/** Opaque identifiers only. A device never receives the account UID or source document path. */
private val portfolioKey = Regex("[0-9a-f]{32}")
private const val MAX_PORTFOLIO_PAGE = 10
private const val MAX_PORTFOLIO_TITLE = 80

internal enum class CreatorKind { REGULAR, EXPERT }

internal data class CreatorScope(val alias: String, val generation: String) {
    fun valid(): Boolean = portfolioKey.matches(alias) && portfolioKey.matches(generation)
}

internal data class CreatorEntry(val kind: CreatorKind, val id: String)

internal data class CreatorInventoryIdentity(val scope: CreatorScope, val name: String)

internal data class CreatorInventoryPage(
    val scope: CreatorScope,
    val kind: CreatorKind,
    val cursor: String?,
    val ids: List<String>,
    val next: String?
)

internal data class CreatorInventoryItem(
    val scope: CreatorScope,
    val entry: CreatorEntry,
    val title: String
)

internal data class CreatorInventorySlice(
    val items: List<CreatorInventoryItem>,
    val next: String?
)

/** Implementations must use exact revocable guest reads, not a latest feed or private account. */
internal interface CreatorInventorySource {
    suspend fun aliasFor(entry: CreatorEntry): CreatorScope?
    suspend fun identity(alias: String): CreatorInventoryIdentity?
    suspend fun page(scope: CreatorScope, kind: CreatorKind, cursor: String?): CreatorInventoryPage?
    suspend fun item(scope: CreatorScope, entry: CreatorEntry): CreatorInventoryItem?
}

/** No default source. The existing route remains until deployment of the wire contract. */
internal class CreatorInventoryReader(private val source: CreatorInventorySource) {
    suspend fun open(entry: CreatorEntry): CreatorInventoryIdentity? {
        if (!portfolioKey.matches(entry.id)) return null
        val scope = source.aliasFor(entry)?.takeIf(CreatorScope::valid)
        return scope?.let { proven ->
            if (readSelected(proven, entry) == null) null else identity(proven)
        }
    }

    suspend fun readPage(
        scope: CreatorScope,
        kind: CreatorKind,
        cursor: String? = null
    ): CreatorInventorySlice? {
        if (!scope.valid() || !validPortfolioCursor(cursor) || identity(scope) == null) return null
        val page = source.page(scope, kind, cursor)
            ?.takeIf { it.matches(scope, kind, cursor) } ?: return null
        val visible = page.ids.mapNotNull { id -> exactItem(scope, CreatorEntry(kind, id)) }
        return CreatorInventorySlice(visible, page.next).takeIf { identity(scope) != null }
    }

    suspend fun readSelected(scope: CreatorScope, entry: CreatorEntry): CreatorInventoryItem? {
        if (!scope.valid() || !portfolioKey.matches(entry.id)) return null
        val item = exactItem(scope, entry)
        return item?.takeIf { identity(scope) != null }
    }

    private suspend fun exactItem(scope: CreatorScope, entry: CreatorEntry): CreatorInventoryItem? =
        source.item(scope, entry)?.takeIf {
            it.scope == scope && it.entry == entry && validPortfolioText(it.title)
        }

    private suspend fun identity(scope: CreatorScope): CreatorInventoryIdentity? =
        source.identity(scope.alias)?.takeIf { it.scope == scope && validPortfolioText(it.name) }
}

private fun CreatorInventoryPage.matches(
    expected: CreatorScope,
    section: CreatorKind,
    requested: String?
): Boolean =
    scope == expected && kind == section && cursor == requested && validPortfolioCursor(next) &&
        (next == null || (next != cursor && ids.isNotEmpty())) && ids.size <= MAX_PORTFOLIO_PAGE &&
        ids.distinct().size == ids.size && ids.all(portfolioKey::matches)

private fun validPortfolioCursor(token: String?): Boolean =
    token == null || portfolioKey.matches(token)

private fun validPortfolioText(value: String): Boolean =
    value.length in 1..MAX_PORTFOLIO_TITLE && value == value.trim() &&
        value.none { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }

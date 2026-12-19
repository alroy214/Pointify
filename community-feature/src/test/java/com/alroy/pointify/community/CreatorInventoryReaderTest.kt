package com.alroy.pointify.community

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CreatorInventoryReaderTest {
    private val scope = CreatorScope("1".repeat(32), "2".repeat(32))
    private val regular = CreatorEntry(CreatorKind.REGULAR, "3".repeat(32))
    private val expert = CreatorEntry(CreatorKind.EXPERT, "4".repeat(32))

    @Test
    fun bothEntriesResolveTheSameCreatorAndConcealedItemsNeverRender() = runTest {
        val source = Fixture(scope, regular, expert)
        val reader = CreatorInventoryReader(source)
        val regularIdentity = reader.open(regular)
        val expertIdentity = reader.open(expert)
        assertEquals(CreatorInventoryIdentity(scope, "Fixture Creator"), regularIdentity)
        assertEquals(regularIdentity, expertIdentity)
        val first = checkNotNull(reader.readPage(scope, CreatorKind.REGULAR))
        assertEquals(listOf(regular), first.items.map { it.entry })
        val next = checkNotNull(first.next)
        assertEquals(
            emptyList<CreatorInventoryItem>(),
            reader.readPage(scope, CreatorKind.REGULAR, next)?.items
        )
        source.concealed = expert
        assertNull(reader.open(expert))
        assertNull(reader.readSelected(scope, expert))
        assertEquals(
            emptyList<CreatorInventoryItem>(),
            reader.readPage(scope, CreatorKind.EXPERT)?.items
        )
    }

    @Test
    fun staleGenerationAndMismatchedSectionAreUnavailable() = runTest {
        val source = Fixture(scope, regular, expert)
        val reader = CreatorInventoryReader(source)
        source.wrongSection = true
        assertNull(reader.readPage(scope, CreatorKind.EXPERT))
        source.wrongSection = false
        source.rotateOnItem = true
        assertNull(reader.readPage(scope, CreatorKind.EXPERT))
    }

    private class Fixture(
        private var scope: CreatorScope,
        private val regular: CreatorEntry,
        private val expert: CreatorEntry
    ) : CreatorInventorySource {
        var concealed: CreatorEntry? = null
        var wrongSection = false
        var rotateOnItem = false

        override suspend fun aliasFor(entry: CreatorEntry): CreatorScope = scope

        override suspend fun identity(alias: String): CreatorInventoryIdentity =
            CreatorInventoryIdentity(scope, "Fixture Creator")

        override suspend fun page(
            scope: CreatorScope,
            kind: CreatorKind,
            cursor: String?
        ): CreatorInventoryPage = CreatorInventoryPage(
            scope = scope,
            kind = if (wrongSection) CreatorKind.REGULAR else kind,
            cursor = cursor,
            ids = if (cursor != null) emptyList() else listOf(
                if (kind == CreatorKind.REGULAR) regular.id else expert.id
            ),
            next = "5".repeat(32).takeIf { kind == CreatorKind.REGULAR && cursor == null }
        )

        override suspend fun item(
            scope: CreatorScope,
            entry: CreatorEntry
        ): CreatorInventoryItem? {
            if (entry == concealed) return null
            if (rotateOnItem) this.scope = scope.copy(generation = "6".repeat(32))
            return CreatorInventoryItem(scope, entry, "Fixture Cursor")
        }
    }
}

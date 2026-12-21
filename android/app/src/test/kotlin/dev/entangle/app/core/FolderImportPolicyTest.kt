package dev.entangle.app.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderImportPolicyTest {
    @Test
    fun aFileIsNewOnlyWhenNoKeyOrTitleMatches() {
        val known = setOf("content://a", "hash-a")

        assertTrue(FolderImportPolicy.isNew("content://b", "hash-b", "New Book", known, setOf("other book")))
        assertFalse(FolderImportPolicy.isNew("content://a", "hash-b", "New Book", known, emptySet()))
        assertFalse(FolderImportPolicy.isNew("content://b", "hash-a", "New Book", known, emptySet()))
        assertFalse(FolderImportPolicy.isNew("content://b", "hash-b", "NEW BOOK", known, setOf("new book")))
    }

    @Test
    fun importRecordsBothKeys() {
        assertTrue(FolderImportPolicy.keysAfterImport("content://a", "hash-a").containsAll(setOf("content://a", "hash-a")))
    }
}

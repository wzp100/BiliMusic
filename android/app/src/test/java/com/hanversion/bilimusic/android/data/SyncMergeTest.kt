package com.hanversion.bilimusic.android.data

import com.hanversion.bilimusic.android.model.Playlist
import com.hanversion.bilimusic.android.model.Tombstone
import com.hanversion.bilimusic.android.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 云同步合并：按 id 取版本较新者，墓碑晚于版本则删除胜出。 */
class SyncMergeTest {

    private fun playlist(id: String, updatedAt: String) = Playlist(
        id = id,
        name = id,
        updatedAt = updatedAt,
    )

    private fun track(id: String, likedAt: String?) = Track(id = id, likedAt = likedAt)

    @Test
    fun newerVersionWinsRegardlessOfSide() {
        val local = listOf(playlist("a", "2026-01-01T00:00:00Z"))
        val remote = listOf(playlist("a", "2026-02-01T00:00:00Z"))
        val result = SyncMerge.merge(local, remote, emptyList(), emptyList(), Playlist::id, Playlist::updatedAt)
        assertEquals(1, result.items.size)
        assertEquals("2026-02-01T00:00:00Z", result.items.first().updatedAt)

        val reversed = SyncMerge.merge(remote, local, emptyList(), emptyList(), Playlist::id, Playlist::updatedAt)
        assertEquals("2026-02-01T00:00:00Z", reversed.items.first().updatedAt)
    }

    @Test
    fun itemsFromBothSidesAreKept() {
        val local = listOf(playlist("a", "2026-01-01T00:00:00Z"))
        val remote = listOf(playlist("b", "2026-01-02T00:00:00Z"))
        val result = SyncMerge.merge(local, remote, emptyList(), emptyList(), Playlist::id, Playlist::updatedAt)
        assertEquals(setOf("a", "b"), result.items.map { it.id }.toSet())
    }

    @Test
    fun tombstoneLaterThanVersionDeletesItem() {
        val local = listOf(playlist("a", "2026-01-01T00:00:00Z"))
        val tombstones = listOf(Tombstone("a", "2026-01-02T00:00:00Z"))
        val result = SyncMerge.merge(local, emptyList(), tombstones, emptyList(), Playlist::id, Playlist::updatedAt)
        assertTrue(result.items.isEmpty())
        // 墓碑完成使命后被剪除，不会永远留在同步文件里。
        assertTrue(result.tombstones.isEmpty())
    }

    @Test
    fun newerVersionSurvivesOlderTombstone() {
        val local = listOf(playlist("a", "2026-03-01T00:00:00Z"))
        val tombstones = listOf(Tombstone("a", "2026-01-02T00:00:00Z"))
        val result = SyncMerge.merge(local, emptyList(), tombstones, emptyList(), Playlist::id, Playlist::updatedAt)
        assertEquals(1, result.items.size)
        // 仍然存活的条目对应的旧墓碑被剪除。
        assertTrue(result.tombstones.isEmpty())
    }

    @Test
    fun tombstoneForUnknownItemIsKept() {
        val tombstones = listOf(Tombstone("ghost", "2026-01-02T00:00:00Z"))
        val result = SyncMerge.merge(emptyList<Playlist>(), emptyList(), tombstones, emptyList(), Playlist::id, Playlist::updatedAt)
        assertTrue(result.items.isEmpty())
        assertEquals(listOf("ghost"), result.tombstones.map { it.id })
    }

    @Test
    fun mergeTombstonesKeepsLatestPerId() {
        val result = SyncMerge.mergeTombstones(
            listOf(Tombstone("a", "2026-01-01T00:00:00Z")),
            listOf(Tombstone("a", "2026-02-01T00:00:00Z"), Tombstone("b", "2026-01-01T00:00:00Z")),
        )
        assertEquals(2, result.size)
        assertEquals("2026-02-01T00:00:00Z", result.first { it.id == "a" }.deletedAt)
    }

    @Test
    fun favoriteWithoutLikedAtUsesEpochVersion() {
        val local = listOf(track("x", null))
        val remote = listOf(track("x", "2026-01-01T00:00:00Z"))
        val result = SyncMerge.merge(
            local,
            remote,
            emptyList(),
            emptyList(),
            Track::id,
            { it.likedAt ?: "1970-01-01T00:00:00.000Z" },
        )
        assertEquals("2026-01-01T00:00:00Z", result.items.first().likedAt)
    }
}

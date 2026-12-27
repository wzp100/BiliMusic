use crate::LyricsState;

/// A positive user offset advances the displayed lyrics. The inverse transformation
/// is used for tap-to-seek. The partition is logarithmic even for very long videos.
pub fn index(state: &LyricsState, position_ms: i64) -> Option<i32> {
    if !state.synced {
        return None;
    }
    let now = position_ms.saturating_add(state.offset_ms);
    state
        .lines
        .partition_point(|l| l.time_ms <= now)
        .checked_sub(1)
        .map(|n| n as i32)
}
pub fn seek(state: &LyricsState, i: i32) -> Option<i64> {
    if !state.synced {
        return None;
    }
    state
        .lines
        .get(usize::try_from(i).ok()?)
        .map(|l| l.time_ms.saturating_sub(state.offset_ms).max(0))
}
pub fn next_boundary(state: &LyricsState, position_ms: i64) -> Option<i64> {
    let next = index(state, position_ms).map_or(0, |i| i + 1);
    seek(state, next)
}

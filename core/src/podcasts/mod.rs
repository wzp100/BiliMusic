use crate::{api::text, discover::track, Track};
use serde_json::Value;

/// Following feed includes articles, forwards and unavailable videos as well as archives.
pub fn episode(item: &Value) -> Option<Track> {
    let modules = &item["modules"];
    let archive = &modules["module_dynamic"]["major"]["archive"];
    let mut t = track(archive)?;
    t.artist = text(&modules["module_author"]["name"]);
    Some(t)
}

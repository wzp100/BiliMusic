#[cfg(all(debug_assertions, feature = "test-transport"))]
mod actor;
mod library;
mod lyric;
mod playback;

use bilimusic_core::*;
use serde_json::{json, Value};

fn songs() -> Vec<Track> {
    let data: Value = serde_json::from_str(include_str!("../fixtures/library.json")).unwrap();
    serde_json::from_value(data["playlists"][0]["tracks"].clone()).unwrap()
}

//! Native responsibilities that do not start with a UI command.
use crate::model::*;

/// Match API and download requests when a native decoder opens a remote URL.
/// No session credentials are passed to the decoder or the media CDN.
#[uniffi::export]
pub fn media_user_agent() -> String {
    crate::network::USER_AGENT.to_owned()
}

/// @feature playback.system
/// @feature playback.background
/// @feature playback.expanded
/// @feature panel.close
/// @feature playback.fullscreen desktop
/// @feature playback.tray desktop
/// @feature playback.minimize windows
/// @feature playback.maximize windows
/// @feature playback.taskbar windows
/// @feature lyrics.desktop desktop
pub trait AudioEngine {
    fn execute(&self, action: AudioAction);
    fn report(&self, instance: i64, signal: AudioSignal, value: i64);
}

/// Persistent shortcuts on desktop. The same destinations can be offered on
/// a tablet when the window has room for a second column.
/// @feature library.sidebar.open desktop
/// @feature library.sidebar.create desktop
pub trait PlaylistSidebar {
    fn open_playlist(&self, id: &str);
    fn new_playlist(&self);
}

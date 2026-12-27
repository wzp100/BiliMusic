use crate::model::*;
impl Default for Settings {
    fn default() -> Self {
        Self {
            theme: Theme::System,
            sidebar_state: Sidebar::Auto,
            play_quality: Quality::High,
            download_quality: Quality::High,
            download_dir: String::new(),
            auto_play: true,
            show_lyrics: true,
            // A fresh installation must not modify an existing WebDAV directory
            // before the user has reviewed the imported library and opted in.
            auto_sync: false,
        }
    }
}

/// Distribution stays with native package managers. Only public version metadata
/// is accepted. Never execute an update script or install a remote renderer.
impl ReleaseInfo {
    pub fn local() -> Self {
        let project = env!("CARGO_PKG_REPOSITORY").to_string();
        Self {
            installed: env!("CARGO_PKG_VERSION").to_owned(),
            latest: None,
            update_available: false,
            releases: format!("{project}/releases"),
            project,
        }
    }
    pub fn from_release(data: &serde_json::Value) -> crate::Result<Self> {
        let mut info = Self::local();
        let tag = data["tag_name"].as_str().ok_or(crate::Error::Response)?;
        let version = semver::Version::parse(tag.strip_prefix('v').unwrap_or(tag))
            .map_err(|_| crate::Error::Response)?;
        if data["draft"] == true || data["prerelease"] == true || !version.pre.is_empty() {
            return Err(crate::Error::Invalid("没有可用的正式版本"));
        }
        info.update_available = version
            > semver::Version::parse(&info.installed).map_err(|_| crate::Error::Response)?;
        info.latest = Some(version.to_string());
        Ok(info)
    }
}

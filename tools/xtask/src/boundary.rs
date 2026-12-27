//! Cheap architecture diagnostics for native sources. Cover the API clients,
//! storage entry points and generated names used by our supported languages.
//! A source scan cannot prove behavior. Platform test results are still required.
use crate::schema::Interface;
use anyhow::{bail, Result};
use regex::Regex;
use std::{path::Path, sync::LazyLock};

// Recognize literals before looking for comments: URLs, escaped quotes and
// comment delimiters in display text must not hide the code after a string.
static NON_CODE: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(
        r#"(?s)//[^\n]*|/\*.*?\*/|<!--.*?-->|""".*?"""|"(?:\\.|[^"\\\n])*"|'(?:\\.|[^'\\\n])*'"#,
    )
    .expect("native comments and literals")
});

/// Mask excluded spans with whitespace, preserving byte offsets and line numbers.
fn mask(text: &str, literals: bool) -> String {
    let mut result = String::with_capacity(text.len());
    let mut start = 0;
    for m in NON_CODE.find_iter(text) {
        if !literals && m.as_str().starts_with(['"', '\'']) {
            continue;
        }
        result.push_str(&text[start..m.start()]);
        result.extend(
            m.as_str()
                .bytes()
                .map(|c| if c == b'\n' { '\n' } else { ' ' }),
        );
        start = m.end();
    }
    result.push_str(&text[start..]);
    result
}

/// UI integration checks need identifier strings but should ignore commented code.
pub fn active_source(text: &str) -> String {
    mask(text, false)
}

pub struct Boundary {
    endpoint: Regex,
    clients: Regex,
    stores: Regex,
    models: Regex,
}

impl Boundary {
    pub fn new(interface: &Interface) -> Result<Self> {
        // Top-level wire keys cover both record and enum definitions. Nested
        // keys describe their fields or variants, which are not type names.
        let names: Vec<_> = interface
            .keys()
            .filter_map(|key| key.strip_prefix("wire:"))
            .filter(|name| !name.contains('.'))
            .map(regex::escape)
            .collect();
        anyhow::ensure!(!names.is_empty(), "no shared models found");
        Ok(Self {
            endpoint: Regex::new(
                r#"(?ix)
                \b(?:api(?:\.live|\.vc)?|passport)\.bilibili\.com\b | \boiapi\.net\b |
                /x/(?:web-interface|passport-login|player/|space/|v2/history|v3/fav) |
                \b(?:from|import|require)\s*(?:\(\s*)?["'](?:axios|@ohos/axios|@ohos\.net\.http|@ohos\.data\.relationalStore|@kit\.NetworkKit|@kit\.ArkData)["']"#,
            )?,
            clients: Regex::new(
                r"(?ix)\b(?:
                System\.Net\.Http | HttpClient | HttpURLConnection | URLSession | NSURLSession |
                Alamofire | Moya | io\.ktor\.client | retrofit2 | okhttp3 | OkHttpClient | WebDavClient
            )\b",
            )?,
            stores: Regex::new(
                r"(?ix)\b(?:
                (?:Microsoft|System|Mono)\.Data\.Sqlite | (?:Microsoft\.)?EntityFrameworkCore |
                android\.database\.sqlite | androidx\.(?:sqlite|room) | java\.sql | openOrCreateDatabase |
                SQLite(?:3(?:_\w+)?|Connection|Command|Database|OpenHelper|Driver)? |
                RoomDatabase | CoreData | SwiftData | GRDB | FMDB
            )\b",
            )?,
            models: Regex::new(&format!(
                r"\b(?:class|interface|record|struct|enum)\s+[@\x60]?({0})\b|\btype\s+({0})\b\s*(?:<[^;{{}}>]+>)?\s*=",
                names.join("|")
            ))?,
        })
    }

    pub fn check(&self, file: &Path, text: &str) -> Result<()> {
        let active = active_source(text);
        let code = mask(text, true);
        for (rule, input, kind) in [
            (&self.endpoint, &active, "business endpoint or module"),
            (&self.clients, &code, "HTTP client"),
            (&self.stores, &code, "database"),
            (&self.models, &code, "shared type"),
        ] {
            if let Some(found) = rule.find(input) {
                let line = 1 + input[..found.start()]
                    .bytes()
                    .filter(|&b| b == b'\n')
                    .count();
                let token = found
                    .as_str()
                    .split_whitespace()
                    .collect::<Vec<_>>()
                    .join(" ");
                bail!(
                    "{}:{line} platform business logic or duplicate model ({kind}): {token}",
                    file.display()
                );
            }
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn policy() -> Boundary {
        Boundary::new(&Interface::from([
            ("wire:Track".into(), String::new()),
            ("wire:Command".into(), String::new()),
            ("wire:Command.Play".into(), String::new()),
        ]))
        .unwrap()
    }

    #[test]
    fn direct_business_dependencies_and_shadow_models_are_rejected() {
        let guard = policy();
        for code in [
            "using Microsoft.Data.Sqlite;",
            "global using Net = global::System.Net.Http.HttpClient;",
            "import class Alamofire.Session",
            "import GRDB",
            "sqlite3_open(path, &db)",
            "import io.ktor.client.*",
            "import androidx.room.Room",
            "context.openOrCreateDatabase(name, 0, null)",
            "import http from '@ohos.net.http';",
            "import { relationalStore } from '@kit.ArkData';",
            "let endpoint = \"https://api.bilibili.com/x/\"",
            "data class\n Track(val id: String)",
            "public sealed record /* manual */ Track(string Id);",
            "sealed interface Command",
            "enum class Command {}",
            "interface Track { id: string }",
        ] {
            let message = guard
                .check(Path::new("source"), &format!("// 注释\n{code}"))
                .unwrap_err()
                .to_string();
            assert!(message.starts_with("source:2 "), "{message}");
        }
    }

    #[test]
    fn type_only_imports_are_distinct_from_manual_aliases() {
        let guard = policy();
        for source in [
            "import { type Track } from './bindings';",
            "import type Track from './bindings';",
            "import { media } from '@kit.MediaKit';",
            "import { asset } from '@kit.AssetStoreKit';",
        ] {
            guard.check(Path::new("view.ets"), source).unwrap();
        }
        for source in [
            "type Track = { id: string };",
            "import axios from '@ohos/axios';",
            "const net = require('axios');",
        ] {
            assert!(
                guard.check(Path::new("view.ets"), source).is_err(),
                "{source}"
            );
        }
    }

    #[test]
    fn system_adapters_display_text_and_comments_remain_legal() {
        let guard = policy();
        let code = r#"
            using Windows.Web.Http.Headers;
            using Windows.Media.Playback;
            import AVFoundation
            import Security
            import androidx.media3.datasource.DefaultHttpDataSource
            import android.webkit.WebView
            import coil.compose.AsyncImage
            struct TrackRow { let item: Track }
            struct Play {}
            /* A comment about struct Track and SQLite. */
            // Do not import Alamofire or call https://api.bilibili.com
            let help = "In \"bilimusic.sqlite3\" do not repeat class Track"
            val text = """Text showing
            import GRDB
            """
            page.loadHTMLString(html, baseURL: URL(string: "https://verify.invalid/"))
            Button("lyrics.offset") // Button("playback.play")
        "#;
        guard.check(Path::new("view"), code).unwrap();
        let active = active_source(code);
        assert!(active.contains("\"lyrics.offset\""));
        assert!(!active.contains("\"playback.play\""));
        assert!(active.contains("https://verify.invalid/"));
    }
}

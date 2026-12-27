//! The platform supplies a feed and a search string. Paging tokens never leave Rust.
use crate::{api::*, discover, network::Api, podcasts, *};
use serde_json::Value;
use std::collections::HashSet;

#[derive(Clone, Debug, Default, PartialEq)]
pub struct Cursor {
    pub page: i32,
    pub marker: String,
    pub view_at: String,
    pub business: String,
}
#[derive(Clone, Debug, PartialEq)]
pub struct Page {
    pub catalog: Catalog,
    pub next: Cursor,
}

impl Page {
    pub fn append(&mut self, more: Page) -> Result<()> {
        if self.catalog.feed != more.catalog.feed || self.catalog.query != more.catalog.query {
            return Err(Error::Cancelled);
        }
        self.catalog.tracks.extend(more.catalog.tracks);
        self.catalog.details.extend(more.catalog.details);
        self.catalog.has_more = more.catalog.has_more && self.next != more.next;
        self.next = more.next;
        self.dedupe();
        Ok(())
    }
    fn dedupe(&mut self) {
        let mut ids = HashSet::new();
        self.catalog.tracks.retain(|t| ids.insert(t.id.clone()));
        self.catalog
            .details
            .retain(|d| !d.id.is_empty() && ids.insert(d.id.clone()));
    }
}

pub fn parse(feed: Feed, query: &str, data: &Value, cursor: Cursor) -> Result<Page> {
    use Feed::*;
    let mut page = Catalog {
        feed,
        query: query.to_owned(),
        tracks: vec![],
        details: vec![],
        has_more: false,
    };
    let mut next = Cursor {
        page: cursor.page + 1,
        ..Default::default()
    };
    let array =
        |val: &Value| -> Result<Vec<Value>> { val.as_array().cloned().ok_or(Error::Response) };
    let rows = match feed {
        Parts => {
            page.tracks = discover::parts(data);
            vec![]
        }
        Category if query.is_empty() => {
            page.details = discover::categories();
            vec![]
        }
        Category | Videos | Users => {
            page.has_more = count(&data["numPages"]) > i64::from(next.page);
            if data["result"].is_null() && data["numResults"] == 0 {
                vec![]
            } else {
                array(&data["result"])?
            }
        }
        Space => {
            page.has_more = count(&data["page"]["count"]) > i64::from(next.page) * 30;
            array(&data["list"]["vlist"])?
        }
        Following => {
            next.marker = text(&data["offset"]);
            page.has_more =
                data["has_more"] == true && !next.marker.is_empty() && next.marker != cursor.marker;
            array(&data["items"])?
        }
        Channel => {
            let rows = if data["archives"].is_array() {
                array(&data["archives"])?
            } else {
                array(&data["item"])?
            };
            page.has_more = rows.len() >= 20;
            rows
        }
        History => {
            next.marker = text(&data["cursor"]["max"]);
            next.business = text(&data["cursor"]["business"]);
            next.view_at = text(&data["cursor"]["view_at"]);
            page.has_more =
                !next.marker.is_empty() && next.marker != "0" && next.marker != cursor.marker;
            array(&data["list"])?
        }
        Comments => {
            page.has_more = count(&data["page"]["count"]) > i64::from(next.page) * 20;
            data["replies"].as_array().cloned().unwrap_or_default()
        }
        Folders if data["count"] == 0 => vec![],
        FolderTracks => {
            page.has_more = data["has_more"] == true;
            if data["medias"].is_null() && data["info"]["media_count"] == 0 {
                vec![]
            } else {
                array(&data["medias"])?
            }
        }
        Folders | Ranking | Hot | NewSongs => array(&data["list"])?,
    };
    for row in rows {
        match feed {
            Users => page.details.push(Detail {
                id: text(&row["mid"]),
                title: discover::clean_title(&text(&row["uname"])),
                subtitle: format!(
                    "{} 粉丝 · {} 视频",
                    count(&row["fans"]),
                    count(&row["videos"])
                ),
                image: discover::image(&row["upic"]),
            }),
            Folders => page.details.push(Detail {
                id: text(&row["id"]),
                title: text(&row["title"]),
                subtitle: format!("{} 首", count(&row["media_count"])),
                image: discover::image(&row["cover"]),
            }),
            Comments => page.details.push(Detail {
                id: first(&row, &["rpid_str", "rpid"]),
                title: text(&row["member"]["uname"]),
                subtitle: text(&row["content"]["message"]),
                image: discover::image(&row["member"]["avatar"]),
            }),
            Following => page.tracks.extend(podcasts::episode(&row)),
            History if row["history"]["business"] != "archive" => {}
            _ => page.tracks.extend(discover::track(&row)),
        }
    }
    let mut p = Page {
        catalog: page,
        next,
    };
    p.dedupe();
    Ok(p)
}

impl Api {
    /// A complete folder is prepared off the actor. Never import a partial
    /// playlist after a failed request or an unbounded, repeating cursor.
    pub async fn folder_tracks(&self, folder: &str) -> Result<Vec<Track>> {
        let mut cursor = Cursor::default();
        let mut tracks = vec![];
        let mut ids = HashSet::new();
        for _ in 0..500 {
            let page = self.browse(Feed::FolderTracks, folder, cursor).await?;
            let before = tracks.len();
            tracks.extend(
                page.catalog
                    .tracks
                    .into_iter()
                    .filter(|t| ids.insert(t.id.clone())),
            );
            if !page.catalog.has_more {
                if tracks.is_empty() {
                    return Err(Error::Invalid("收藏夹中没有可播放的曲目"));
                }
                return Ok(tracks);
            }
            if before == tracks.len() && before > 0 {
                return Err(Error::Response);
            }
            cursor = page.next;
        }
        Err(Error::Invalid("收藏夹分页超出限制"))
    }

    pub async fn browse(&self, feed: Feed, query: &str, cursor: Cursor) -> Result<Page> {
        use Feed::*;
        let pn = (cursor.page + 1).to_string();
        let q = query.trim();
        if matches!(
            feed,
            Videos | Users | Space | Comments | Parts | FolderTracks
        ) && q.is_empty()
        {
            return Err(Error::Invalid("请输入搜索内容或资源标识"));
        }
        let data = match feed {
            Ranking => {
                self.bootstrap().await;
                self.get(
                    "/x/web-interface/ranking/v2",
                    &[("rid", "1003"), ("type", "all")],
                )
                .await?
            }
            Channel => {
                self.bootstrap().await;
                let region = self
                    .get(
                        "/x/web-interface/dynamic/region",
                        &[("rid", "3"), ("pn", &pn), ("ps", "20")],
                    )
                    .await;
                match region {
                    Ok(v)
                        if v["archives"]
                            .as_array()
                            .is_some_and(|items| !items.is_empty()) =>
                    {
                        v
                    }
                    Err(
                        error @ (Error::Verification
                        | Error::RateLimited
                        | Error::Session
                        | Error::Access),
                    ) => return Err(error),
                    _ => {
                        self.get(
                            "/x/web-interface/index/top/rcmd",
                            &[("ps", "20"), ("fresh_idx", &pn)],
                        )
                        .await?
                    }
                }
            }
            Hot => {
                self.get(
                    "/x/centralization/interface/music/comprehensive/web/rank",
                    &[("pn", "1"), ("ps", "30")],
                )
                .await?
            }
            NewSongs => {
                self.get("/x/centralization/interface/new/music", &[])
                    .await?
            }
            Category if q.is_empty() => Value::Null,
            Category | Videos | Users => {
                self.signed(
                    "/x/web-interface/wbi/search/type",
                    &[
                        (
                            "search_type",
                            if feed == Users { "bili_user" } else { "video" },
                        ),
                        ("keyword", q),
                        ("page", &pn),
                        ("page_size", "20"),
                    ],
                )
                .await?
            }
            Space => {
                self.signed(
                    "/x/space/wbi/arc/search",
                    &[
                        ("mid", q),
                        ("pn", &pn),
                        ("ps", "30"),
                        ("order", "pubdate"),
                        ("platform", "web"),
                    ],
                )
                .await?
            }
            Following => {
                self.get(
                    "/x/polymer/web-dynamic/v1/feed/all",
                    &[
                        ("type", "video"),
                        ("timezone_offset", "-480"),
                        ("offset", &cursor.marker),
                    ],
                )
                .await?
            }
            Parts => self.get("/x/web-interface/view", &[("bvid", q)]).await?,
            Comments => {
                let aid = if q.starts_with("BV") {
                    required(&self.get("/x/web-interface/view", &[("bvid", q)]).await?["aid"])?
                } else {
                    q.into()
                };
                self.get(
                    "/x/v2/reply",
                    &[
                        ("type", "1"),
                        ("oid", &aid),
                        ("pn", &pn),
                        ("ps", "20"),
                        ("sort", "2"),
                    ],
                )
                .await?
            }
            History => {
                self.get(
                    "/x/web-interface/history/cursor",
                    &[
                        (
                            "max",
                            if cursor.marker.is_empty() {
                                "0"
                            } else {
                                &cursor.marker
                            },
                        ),
                        (
                            "view_at",
                            if cursor.view_at.is_empty() {
                                "0"
                            } else {
                                &cursor.view_at
                            },
                        ),
                        ("business", &cursor.business),
                        ("ps", "30"),
                    ],
                )
                .await?
            }
            Folders => {
                let mid = self.cookie("DedeUserID").ok_or(Error::Session)?;
                self.get("/x/v3/fav/folder/created/list-all", &[("up_mid", &mid)])
                    .await?
            }
            FolderTracks => {
                self.get(
                    "/x/v3/fav/resource/list",
                    &[
                        ("media_id", q),
                        ("pn", &pn),
                        ("ps", "20"),
                        ("order", "mtime"),
                        ("type", "0"),
                        ("platform", "web"),
                    ],
                )
                .await?
            }
        };
        parse(feed, q, &data, cursor)
    }
}

use super::{
    matching, normalize,
    providers::{bilibili, qqmusic, OptionData},
};
use crate::{network::Api, *};

pub async fn load(api: &Api, item: &OptionData) -> Result<LyricsState> {
    let mut state = match item.candidate.source {
        LyricsSource::Subtitle => bilibili::parse(&api.external_json(&item.url, &[]).await?)?,
        LyricsSource::QqMusic => qqmusic::load(api, &item.candidate.id).await?,
        LyricsSource::Imported => return Err(Error::Invalid("请直接导入歌词")),
    };
    state.selected = Some(item.candidate.id.clone());
    Ok(state)
}
pub async fn auto(api: &Api, t: &Track) -> Result<LyricsState> {
    if let Ok(subs) = bilibili::options(api, t).await {
        for sub in subs.iter().take(3) {
            if let Ok(state) = load(api, sub).await {
                return Ok(state);
            }
        }
    }
    let mut candidates = vec![];
    for query in normalize::keywords(&t.title).iter().take(3) {
        candidates.extend(
            qqmusic::search(api, query)
                .await?
                .into_iter()
                .map(|o| o.candidate),
        );
        if let Some(c) = matching::best(t, &candidates) {
            return load(
                api,
                &OptionData {
                    candidate: c.clone(),
                    url: String::new(),
                },
            )
            .await;
        }
    }
    Ok(LyricsState {
        status: LyricsStatus::Missing,
        ..Default::default()
    })
}

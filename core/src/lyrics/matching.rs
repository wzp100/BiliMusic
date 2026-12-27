use super::normalize::key;
use crate::*;

fn similarity(a: &str, b: &str) -> f64 {
    if a.is_empty() || b.is_empty() {
        return 0.;
    }
    if a == b {
        return 1.;
    }
    if a.contains(b) || b.contains(a) {
        return 0.85;
    }
    fn pairs(s: &str) -> std::collections::HashSet<(char, char)> {
        s.chars().zip(s.chars().skip(1)).collect()
    }
    let (l, r) = (pairs(a), pairs(b));
    2. * l.intersection(&r).count() as f64 / (l.len() + r.len()).max(1) as f64
}
pub fn score(t: &Track, c: &Candidate) -> f64 {
    let title = key(&t.title);
    let name = key(&c.title);
    let m = similarity(&title, &name);
    let artist = similarity(&key(&t.artist), &key(&c.artist));
    let album = similarity(
        &key(t.album_title.as_deref().unwrap_or_default()),
        &key(&c.album),
    );
    let penalty = if ["伴奏", "karaoke", "cover", "翻唱", "instrumental"]
        .iter()
        .any(|s| name.contains(s) && !title.contains(s))
    {
        0.4
    } else {
        0.
    };
    let delta = (t.duration - c.duration).abs();
    let duration = if t.duration > 0. && c.duration > 0. {
        (1. - delta / 30.).max(-1.)
    } else {
        0.
    };
    m * 0.62 + artist * 0.2 + album * 0.05 + duration * 0.13 - penalty
}
pub fn best<'a>(track: &Track, candidates: &'a [Candidate]) -> Option<&'a Candidate> {
    candidates
        .iter()
        .filter(|c| {
            track.duration <= 0.
                || (c.duration > 0.
                    && (track.duration - c.duration).abs()
                        <= (0.1 * track.duration).clamp(12., 45.))
        })
        .map(|c| (score(track, c), c))
        .filter(|(score, _)| *score >= 0.5)
        .max_by(|a, b| a.0.total_cmp(&b.0))
        .map(|(_, c)| c)
}

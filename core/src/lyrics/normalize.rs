use regex::Regex;
use std::sync::LazyLock;
use unicode_normalization::UnicodeNormalization;

pub fn key(s: &str) -> String {
    s.nfkc()
        .flat_map(char::to_lowercase)
        .filter(|c| c.is_alphanumeric())
        .collect()
}

pub fn keywords(title: &str) -> Vec<String> {
    static QUOTES: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r#"[《「『“\"]([^》」』”\"]{1,80})[》」』”\"]"#).unwrap());
    static NOISE: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(r"(?i)\b(official|music video|mv|live|hd|4k|1080p|lyrics?|audio|p\d+)\b|官方版?|现场版?|完整版|纯享版?|高音质|无损音质|无损|动态歌词|歌词版|超清|修复版|高清修复|重制版|中日字幕|双语字幕|字幕|试听|翻唱|原唱|直播弹唱|混剪|弹唱|珍藏|教学|讲解|合集|歌单|循环|精选|盘点|排行榜|榜单|一小时|附下载地址|下载地址").unwrap()
    });
    let title = title.nfkc().collect::<String>();
    let mut candidates: Vec<String> = QUOTES
        .captures_iter(&title)
        .map(|cap| cap[1].trim().to_owned())
        .collect();
    let cleaned = NOISE.replace_all(&title, " ");
    let clean = cleaned.replace(
        [
            '【', '】', '[', ']', '(', ')', '《', '》', '「', '」', '“', '”',
        ],
        " ",
    );
    candidates.push(clean.split_whitespace().collect::<Vec<_>>().join(" "));
    candidates.extend(
        clean
            .split(['|', '·', '-', '/', '丨'])
            .map(|s| s.trim().to_string()),
    );
    let mut unique = std::collections::HashSet::new();
    candidates.retain(|c| {
        let k = key(c);
        !k.is_empty() && !k.starts_with("bv1") && c.chars().count() <= 100 && unique.insert(k)
    });
    candidates.truncate(5);
    candidates
}

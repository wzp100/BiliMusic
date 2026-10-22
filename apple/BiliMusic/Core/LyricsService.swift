import Foundation

struct LyricLine: Hashable, Sendable {
    var time: TimeInterval
    var text: String
}

struct LyricResult: Hashable, Sendable {
    var lines: [LyricLine]
    var synced: Bool
    var instrumental: Bool
    var trackName: String
    var artistName: String
    var sourceId: String
}

struct LyricCandidate: Identifiable, Hashable, Sendable {
    var id: String
    var trackName: String
    var artistName: String
    var albumName: String
    var duration: TimeInterval
    var image: String
}

struct OfficialSubtitleOption: Identifiable, Hashable, Sendable {
    var id: String
    var label: String
}

/// 歌词服务。
///
/// 数据源：OIAPI QQ Music Lyric（搜索候选 + LRC），以及 B站官方视频字幕。
/// B站视频标题会被清洗成更适合歌词检索的关键词，再按候选评分择优。
actor LyricsService {
    static let shared = LyricsService()

    private static let oiapi = "https://www.oiapi.net/api/QQMusicLyric"
    private var resultCache: [String: LyricResult?] = [:]
    private var subtitleContextCache: [String: SubtitleContext?] = [:]
    private var subtitleFileCache: [String: BiliSubtitleFile] = [:]

    // MARK: - 对外接口

    func lyric(for track: Track) async -> LyricResult? {
        let key = cacheKey(track)
        if let cached = resultCache[key] { return cached }

        // 官方字幕优先（更贴合视频本身），失败再查 QQ 音乐。
        if let subtitle = await officialSubtitle(for: track) {
            let result = LyricResult(
                lines: subtitle.lines.map { LyricLine(time: $0.from, text: $0.content) },
                synced: true,
                instrumental: false,
                trackName: track.title,
                artistName: track.artist,
                sourceId: subtitle.sourceId
            )
            resultCache[key] = result
            return result
        }

        let result = await matchQQMusic(track: track)
        resultCache[key] = result
        return result
    }

    func clearCache(for track: Track) {
        resultCache[cacheKey(track)] = nil
    }

    func searchCandidates(_ keyword: String, limit: Int = 10) async -> [LyricCandidate] {
        guard !keyword.trimmingCharacters(in: .whitespaces).isEmpty else { return [] }
        guard let json = await fetchJSON(url: Self.oiapi, params: [
            "keyword": keyword, "page": "1", "limit": String(limit), "type": "json",
        ]) else { return [] }
        guard let rows = json["data"] as? [[String: Any]] else { return [] }
        return rows.compactMap { row in
            guard let name = row["name"] as? String, !name.isEmpty else { return nil }
            let id = stringValue(row["id"])
            guard !id.isEmpty else { return nil }
            let singers = row["singer"] as? [String] ?? []
            return LyricCandidate(
                id: id,
                trackName: name,
                artistName: singers.joined(separator: " / "),
                albumName: stringValue(row["album"]),
                duration: TimeInterval(Int(stringValue(row["duration"])) ?? 0),
                image: stringValue(row["image"])
            )
        }
    }

    func chooseCandidate(_ candidate: LyricCandidate, for track: Track) async -> LyricResult? {
        guard let lrc = await fetchLyricContent(id: candidate.id) else { return nil }
        let lines = parseLRC(lrc)
        let result = LyricResult(
            lines: lines,
            synced: !lines.isEmpty && lines.allSatisfy { $0.time >= 0 },
            instrumental: lines.isEmpty && lrc.contains("纯音乐"),
            trackName: candidate.trackName,
            artistName: candidate.artistName,
            sourceId: "oiapi:\(candidate.id)"
        )
        resultCache[cacheKey(track)] = result
        return result
    }

    func officialSubtitleOptions(for track: Track) async -> [OfficialSubtitleOption] {
        guard let context = await subtitleContext(for: track) else { return [] }
        return sortedSubtitles(context.subtitles).map { item in
            let index = context.subtitles.firstIndex(of: item) ?? 0
            return OfficialSubtitleOption(
                id: subtitleOptionID(item, index: index),
                label: item.lan_doc.isEmpty ? item.lan : item.lan_doc
            )
        }
    }

    func chooseOfficialSubtitle(_ id: String, for track: Track) async -> LyricResult? {
        guard let subtitle = await officialSubtitle(for: track, optionID: id) else { return nil }
        let result = LyricResult(
            lines: subtitle.lines.map { LyricLine(time: $0.from, text: $0.content) },
            synced: true,
            instrumental: false,
            trackName: track.title,
            artistName: track.artist,
            sourceId: subtitle.sourceId
        )
        resultCache[cacheKey(track)] = result
        return result
    }

    // MARK: - QQ 音乐匹配

    private func matchQQMusic(track: Track) async -> LyricResult? {
        for keyword in queryCandidates(track.title) {
            let candidates = await searchCandidates(keyword, limit: 10)
            guard !candidates.isEmpty else { continue }

            let scored = candidates
                .map { candidate in (candidate: candidate, score: score(candidate, track: track)) }
                .sorted { $0.score > $1.score }

            for entry in scored where entry.score > 0 {
                guard let lrc = await fetchLyricContent(id: entry.candidate.id) else { continue }
                let lines = parseLRC(lrc)
                guard !lines.isEmpty else { continue }
                return LyricResult(
                    lines: lines,
                    synced: lines.allSatisfy { $0.time >= 0 },
                    instrumental: false,
                    trackName: entry.candidate.trackName,
                    artistName: entry.candidate.artistName,
                    sourceId: "oiapi:\(entry.candidate.id)"
                )
            }
        }
        return nil
    }

    /// 候选打分：曲名相似度为主，歌手与时长作为加权与过滤条件。
    private func score(_ candidate: LyricCandidate, track: Track) -> Double {
        let target = normalizeForCompare(cleanTitle(track.title))
        let found = normalizeForCompare(candidate.trackName)
        guard !target.isEmpty, !found.isEmpty else { return 0 }

        var score = 0.0
        if found == target {
            score += 12
        } else if found.contains(target) || target.contains(found) {
            score += 7
        } else {
            let ratio = similarity(target, found)
            guard ratio >= 0.62 else { return 0 }
            score += ratio * 6
        }

        // 歌手：UP 主名往往就是歌手，命中显著加分。
        let artistKey = normalizeForCompare(track.artist)
        let candidateArtist = normalizeForCompare(candidate.artistName)
        if !artistKey.isEmpty, !candidateArtist.isEmpty {
            if candidateArtist.contains(artistKey) || artistKey.contains(candidateArtist) {
                score += 4
            }
        }
        score += similarity(artistKey, candidateArtist) * 2

        // 时长接近（±8 秒）说明大概率同版本。
        if track.duration > 0, candidate.duration > 0 {
            let delta = abs(track.duration - candidate.duration)
            if delta <= 8 { score += 3 } else if delta <= 20 { score += 1 }
        }
        return score
    }

    private func similarity(_ lhs: String, _ rhs: String) -> Double {
        guard !lhs.isEmpty, !rhs.isEmpty else { return 0 }
        let a = Array(lhs), b = Array(rhs)
        var previous = Array(0...b.count)
        var current = [Int](repeating: 0, count: b.count + 1)
        for i in 1...a.count {
            current[0] = i
            for j in 1...b.count {
                current[j] = a[i - 1] == b[j - 1]
                    ? previous[j - 1]
                    : min(previous[j - 1], previous[j], current[j - 1]) + 1
            }
            previous = current
        }
        let distance = Double(previous[b.count])
        return 1 - distance / Double(max(a.count, b.count))
    }

    // MARK: - OIAPI

    private func fetchLyricContent(id: String) async -> String? {
        guard let json = await fetchJSON(url: Self.oiapi, params: [
            "id": id, "format": "lrc", "type": "json",
        ]) else { return nil }

        if let content = json["content"] as? String, !content.isEmpty { return content }
        if let typo = json["conteng"] as? String, !typo.isEmpty { return typo }
        if let payload = json["data"] as? String, !payload.isEmpty { return payload }
        if let payload = json["data"] as? [String: Any] {
            if let content = payload["content"] as? String, !content.isEmpty { return content }
            if let typo = payload["conteng"] as? String, !typo.isEmpty { return typo }
            // 部分返回把歌词放在 message 里。
            if let message = json["message"] as? String, message.contains("[") { return message }
        }
        if let message = json["message"] as? String, message.contains("[") { return message }
        return nil
    }

    private func fetchJSON(url: String, params: [String: String]) async -> [String: Any]? {
        guard var comps = URLComponents(string: url) else { return nil }
        comps.queryItems = params.map { URLQueryItem(name: $0.key, value: $0.value) }
        guard let finalURL = comps.url else { return nil }
        var request = URLRequest(url: finalURL)
        request.timeoutInterval = 10
        guard let (data, _) = try? await URLSession.shared.data(for: request),
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            return nil
        }
        return json
    }

    // MARK: - LRC 解析

    private static let timeTag = try! NSRegularExpression(pattern: #"\[(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?\]"#)
    private static let metaPrefixes = ["ti:", "ar:", "al:", "by:", "offset:", "kana:", "tool:", "length:"]

    /// 同时支持一行多时间戳与 `[mm:ss.xx]` 毫秒补位。
    func parseLRC(_ lrc: String) -> [LyricLine] {
        var lines: [LyricLine] = []
        for rawLine in lrc.split(separator: "\n", omittingEmptySubsequences: false) {
            let line = String(rawLine)
            let range = NSRange(line.startIndex..<line.endIndex, in: line)
            let matches = Self.timeTag.matches(in: line, range: range)
            guard !matches.isEmpty else { continue }

            var times: [TimeInterval] = []
            for match in matches {
                guard let minuteRange = Range(match.range(at: 1), in: line),
                      let secondRange = Range(match.range(at: 2), in: line) else { continue }
                let minutes = Double(line[minuteRange]) ?? 0
                let seconds = Double(line[secondRange]) ?? 0
                var fraction = 0.0
                if let fractionRange = Range(match.range(at: 3), in: line) {
                    let raw = String(line[fractionRange]).padding(toLength: 3, withPad: "0", startingAt: 0)
                    fraction = (Double(raw.prefix(3)) ?? 0) / 1000
                }
                times.append(minutes * 60 + seconds + fraction)
            }
            guard !times.isEmpty else { continue }

            let text = Self.timeTag.stringByReplacingMatches(in: line, range: range, withTemplate: "")
                .trimmingCharacters(in: .whitespaces)
            guard !text.isEmpty else { continue }
            guard !Self.metaPrefixes.contains(where: { text.lowercased().hasPrefix($0) }) else { continue }

            for time in times {
                lines.append(LyricLine(time: time, text: text))
            }
        }
        return lines.sorted { $0.time < $1.time }
    }

    // MARK: - B站官方字幕

    private struct SubtitleContext {
        var bvid: String
        var cid: Int
        var subtitles: [PlayerSubtitleItem]
    }

    private func subtitleContext(for track: Track) async -> SubtitleContext? {
        let bvid = track.bvid.isEmpty ? track.id : track.bvid
        guard !bvid.isEmpty else { return nil }
        let pageNumber = pageNumber(from: track)
        let key = "\(bvid):\(track.cid ?? "")-p\(pageNumber ?? 0)"
        if let cached = subtitleContextCache[key] { return cached }

        var result: SubtitleContext?
        if let detail = try? await BiliVideoAPI.detail(bvid: bvid) {
            for cid in candidateCIDs(track: track, detail: detail, pageNumber: pageNumber) {
                if let subtitles = try? await playerSubtitles(bvid: bvid, cid: cid), !subtitles.isEmpty {
                    result = SubtitleContext(bvid: bvid, cid: cid, subtitles: subtitles)
                    break
                }
            }
        }
        subtitleContextCache[key] = result
        return result
    }

    private func candidateCIDs(track: Track, detail: VideoDetail, pageNumber: Int?) -> [Int] {
        if let cid = track.cid.flatMap({ Int($0) }), cid > 0 { return [cid] }
        if detail.pages.count > 1 {
            if let pageNumber, let page = detail.pages.first(where: { $0.page == pageNumber }) {
                return [page.cid]
            }
            return detail.pages.map(\.cid)
        }
        return [detail.cid] + detail.pages.map(\.cid)
    }

    private func pageNumber(from track: Track) -> Int? {
        if !track.videoUrl.isEmpty,
           let comps = URLComponents(string: track.videoUrl),
           let value = comps.queryItems?.first(where: { $0.name == "p" })?.value,
           let page = Int(value), page > 0 {
            return page
        }
        guard let raw = track.id.firstCapture(#"-p(\d+)$"#) else { return nil }
        return Int(raw)
    }

    private func playerSubtitles(bvid: String, cid: Int) async throws -> [PlayerSubtitleItem] {
        let query = try await BiliSession.shared.signedQuery([
            "bvid": bvid,
            "cid": String(cid),
            "isGaiaAvoided": "false",
            "web_location": "1315873",
        ])
        guard let url = URL(string: BiliEndpoints.api + "/x/player/wbi/v2?" + query) else {
            throw BiliError.transport("非法字幕地址")
        }
        var request = URLRequest(url: url)
        request.setValue("https://www.bilibili.com/video/\(bvid)", forHTTPHeaderField: "Referer")
        let (data, _) = try await URLSession.shared.data(for: request)
        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let payload = json["data"] as? [String: Any] else { return [] }
        let subtitle = payload["subtitle"] as? [String: Any] ?? [:]
        return (subtitle["subtitles"] as? [[String: Any]] ?? []).compactMap { row in
            let url = stringValue(row["subtitle_url"])
            guard !url.isEmpty else { return nil }
            return PlayerSubtitleItem(
                lan: stringValue(row["lan"]),
                lan_doc: stringValue(row["lan_doc"]),
                subtitleURL: url
            )
        }
    }

    private func officialSubtitle(for track: Track, optionID: String? = nil) async -> OfficialSubtitle? {
        guard let context = await subtitleContext(for: track) else { return nil }

        let ordered: [(PlayerSubtitleItem, Int)]
        if let optionID {
            ordered = context.subtitles.enumerated()
                .filter { subtitleOptionID($0.element, index: $0.offset) == optionID }
                .map { ($0.element, $0.offset) }
        } else {
            ordered = sortedSubtitles(context.subtitles).map { item in
                (item, context.subtitles.firstIndex(of: item) ?? 0)
            }
        }

        for (item, index) in ordered {
            guard let file = try? await subtitleFile(item.subtitleURL) else {
                if optionID != nil { return nil }
                continue
            }
            let lines = (file.body ?? []).compactMap { row -> SubtitleLine? in
                guard !row.content.isEmpty else { return nil }
                return SubtitleLine(from: row.from, to: row.to, content: row.content)
            }
            guard !lines.isEmpty else { continue }
            return OfficialSubtitle(
                lines: lines,
                lang: item.lan_doc.isEmpty ? item.lan : item.lan_doc,
                sourceId: "bili-subtitle-v2:\(context.bvid):\(context.cid):\(subtitleOptionID(item, index: index))"
            )
        }
        return nil
    }

    private func subtitleFile(_ urlString: String) async throws -> BiliSubtitleFile {
        let normalized = normalizeBiliImageUrl(urlString)
        if let cached = subtitleFileCache[normalized] { return cached }
        guard let url = URL(string: normalized) else { throw BiliError.transport("非法字幕文件地址") }
        var request = URLRequest(url: url)
        request.setValue("https://www.bilibili.com", forHTTPHeaderField: "Referer")
        let (data, _) = try await URLSession.shared.data(for: request)
        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw BiliError.decode("字幕文件解析失败")
        }
        let body = (json["body"] as? [[String: Any]] ?? []).compactMap { row -> SubtitleLine? in
            guard let content = row["content"] as? String else { return nil }
            let from = (row["from"] as? Double) ?? Double(row["from"] as? Int ?? 0)
            let to = (row["to"] as? Double) ?? Double(row["to"] as? Int ?? 0)
            return SubtitleLine(from: from, to: to, content: content)
        }
        let file = BiliSubtitleFile(body: body)
        subtitleFileCache[normalized] = file
        return file
    }

    private func sortedSubtitles(_ subtitles: [PlayerSubtitleItem]) -> [PlayerSubtitleItem] {
        subtitles.enumerated()
            .sorted { lhs, rhs in
                let a = preference(lhs.element), b = preference(rhs.element)
                return a == b ? lhs.offset < rhs.offset : a < b
            }
            .map(\.element)
    }

    /// 简体中文 > 中文 > 日文 > 英文 > 其它。
    private func preference(_ item: PlayerSubtitleItem) -> Int {
        let key = "\(item.lan) \(item.lan_doc)".lowercased()
        if key.contains("zh-hans") || key.contains("简体") { return 0 }
        if key.contains("zh") || key.contains("中文") || key.contains("chinese") { return 1 }
        if key.contains("ja") || key.contains("jp") || key.contains("日文") || key.contains("日语") { return 2 }
        if key.contains("en") || key.contains("英文") || key.contains("english") { return 3 }
        return 4
    }

    private func subtitleOptionID(_ item: PlayerSubtitleItem, index: Int) -> String {
        let basis = "\(item.subtitleURL):\(item.lan)"
        var hash = 5381
        for scalar in basis.unicodeScalars {
            hash = ((hash << 5) &+ hash) &+ Int(scalar.value)
        }
        return "\(index):\(abs(hash))"
    }

    // MARK: - 标题清洗
    //
    // 与 Electron 端 `src/services/lyrics.ts` 保持一致：先归一化，
    // 去掉「发现《》」引用与噪声词，再切出短查询串。

    private static let noise = try! NSRegularExpression(
        pattern: #"(official|lyrics?|audio|video|m\/?v|hd|4k|8k|live|cover|remix|remaster|reimagined|suno|feat\.?|ft\.?|prod\.?|demo|hi-?res|ost|bgm|歌词|动态歌词|高音质|无损|纯享|完整版|官方|现场|翻唱|翻自|改编|原唱|伴奏|钢琴版|弹唱|直播|街唱|试听|修复|重制|超清|字幕|珍藏|节目|片段|合集|歌单|循环|精选|盘点|排行|榜单|小时|分钟|首|教学|讲解)"#,
        options: [.caseInsensitive]
    )
    private static let cjkNoise = try! NSRegularExpression(
        pattern: #"(官方版|官方MV|官方音频|官方|现场版|现场|完整版|纯享版|纯享|高音质|无损音质|无损|动态歌词|歌词版|超清|修复版|高清修复|重制版|中日字幕|双语字幕|字幕|试听|伴奏|钢琴版|翻唱|翻自|改编|原唱|纯音乐|直播弹唱|弹唱|街唱|男声|女声|原调|弱混|珍藏|教学|讲解|课程|合集|歌单|循环|精选|盘点|排行榜|榜单|一小时|小时|分钟|首|后台播放|附下载地址|下载地址)"#
    )
    private static let latinNoise = try! NSRegularExpression(
        pattern: #"\b(official|lyrics?|audio|video|m\/?v|mv|hd|4k|8k|live|cover|remix|remaster(?:ed)?|reimagined|suno|hi-?res|ost|bgm)\b"#,
        options: [.caseInsensitive]
    )
    private static let separators = try! NSRegularExpression(pattern: #"[-–—_|/\\·•～~「」『』"'`*:：，,;；]"#)
    private static let emoji = try! NSRegularExpression(
        pattern: #"[\x{1F000}-\x{1FAFF}\x{2600}-\x{27BF}\x{2190}-\x{21FF}\x{2B00}-\x{2BFF}]"#
    )
    private static let cjkQuote = try! NSRegularExpression(pattern: #"[《<]([^》>]+)[》>]"#)
    private static let leadingTrackNo = try! NSRegularExpression(
        pattern: #"^(?:p\s*)?\d{1,4}\s*(?:[.)、．:：-]|集|首)\s*"#,
        options: [.caseInsensitive]
    )

    func cleanTitle(_ raw: String) -> String {
        guard !raw.isEmpty else { return "" }
        var text = raw.precomposedStringWithCompatibilityMapping
        text = Self.cjkQuote.stringByReplacingMatches(
            in: text, range: text.fullRange, withTemplate: " $1 "
        )
        // 括号内是噪声词时整块丢弃，否则保留内容。
        text = text.replacingOccurrences(
            of: #"[【\[(（]([^】\])）]*)[】\])）]"#,
            with: " $1 ",
            options: .regularExpression
        )
        let cleaned = cleanSegment(text)
        if cleaned.isEmpty {
            return String(raw.trimmingCharacters(in: .whitespaces).prefix(40))
        }
        return cleaned
    }

    private func cleanSegment(_ raw: String) -> String {
        guard !raw.isEmpty else { return "" }
        var text = raw
        text = Self.leadingTrackNo.stringByReplacingMatches(in: text, range: text.fullRange, withTemplate: " ")
        text = text.replacingOccurrences(of: "#[^\\s#]+", with: " ", options: .regularExpression)
        text = Self.emoji.stringByReplacingMatches(in: text, range: text.fullRange, withTemplate: " ")
        text = text.replacingOccurrences(of: "[!！?？.。]+", with: " ", options: .regularExpression)
        text = Self.cjkNoise.stringByReplacingMatches(in: text, range: text.fullRange, withTemplate: " ")
        text = Self.latinNoise.stringByReplacingMatches(in: text, range: text.fullRange, withTemplate: " ")
        text = text.replacingOccurrences(
            of: "\\b\\d+\\s*(?:首|小时|分钟|mins?|hours?)\\b",
            with: " ",
            options: [.regularExpression, .caseInsensitive]
        )
        text = Self.separators.stringByReplacingMatches(in: text, range: text.fullRange, withTemplate: " ")
        return text
            .replacingOccurrences(of: "\\s+", with: " ", options: .regularExpression)
            .trimmingCharacters(in: .whitespaces)
    }

    /// 生成查询候选：引用标题、片段、清洗后的整串，以及其中的关键词。
    private func queryCandidates(_ raw: String) -> [String] {
        var out: [String] = []
        func push(_ value: String) {
            let trimmed = value.replacingOccurrences(of: "\\s+", with: " ", options: .regularExpression)
                .trimmingCharacters(in: .whitespaces)
            guard trimmed.count >= 2 else { return }
            let key = normalizeForCompare(trimmed)
            guard !out.contains(where: { normalizeForCompare($0) == key }) else { return }
            out.append(trimmed)
        }

        let normalized = raw.precomposedStringWithCompatibilityMapping
        let quoted = Self.cjkQuote.matches(in: normalized, range: normalized.fullRange).compactMap { match -> String? in
            guard let range = Range(match.range(at: 1), in: normalized) else { return nil }
            return cleanSegment(String(normalized[range]))
        }

        for title in quoted {
            push(title)
            push(cleanTitle(raw))
        }

        let parts = normalized
            .replacingOccurrences(of: #"[《<]([^》>]+)[》>]"#, with: " $1 ", options: .regularExpression)
            .components(separatedBy: CharacterSet(charactersIn: "【】[]()（）-–—_|/\\·•～~「」『』\"'`*:：，,;；"))
        for part in parts {
            let cleaned = cleanSegment(part)
            guard !cleaned.isEmpty, !Self.noise.matches(cleaned) else { continue }
            push(cleaned)
        }

        push(cleanTitle(raw))
        for token in cleanTitle(raw).split(separator: " ") where token.count > 1 {
            guard !Self.noise.matches(String(token)) else { continue }
            push(String(token))
        }

        return Array(out.filter { !$0.matchesRegex(#"^(av|bv)[\da-z]+$"#, options: [.caseInsensitive]) }.prefix(8))
    }

    private func normalizeForCompare(_ value: String) -> String {
        value.lowercased()
            .replacingOccurrences(of: "\\s+", with: "", options: .regularExpression)
            .replacingOccurrences(of: "[^0-9a-z\\u4e00-\\u9fa5]", with: "", options: .regularExpression)
    }

    private func cacheKey(_ track: Track) -> String {
        "\(track.id):\(track.bvid):\(track.cid ?? ""):\(track.title)"
    }

    private func stringValue(_ value: Any?) -> String {
        switch value {
        case let v as String: return v
        case let v as Int: return String(v)
        case let v as Double: return String(Int(v))
        default: return ""
        }
    }
}

struct PlayerSubtitleItem: Hashable, Sendable {
    var lan: String
    var lan_doc: String
    var subtitleURL: String
}

struct SubtitleLine: Hashable, Sendable {
    var from: TimeInterval
    var to: TimeInterval
    var content: String
}

struct BiliSubtitleFile: Hashable, Sendable {
    var body: [SubtitleLine]?
}

private struct OfficialSubtitle {
    var lines: [SubtitleLine]
    var lang: String
    var sourceId: String
}

private extension String {
    var fullRange: NSRange { NSRange(startIndex..<endIndex, in: self) }

    /// 返回第一个捕获组的内容（无捕获组时返回整体）。
    func firstCapture(_ pattern: String) -> String? {
        guard let regex = try? NSRegularExpression(pattern: pattern) else { return nil }
        guard let match = regex.firstMatch(in: self, range: fullRange) else { return nil }
        let captured = match.numberOfRanges > 1 ? match.range(at: 1) : match.range
        guard let captureRange = Range(captured, in: self) else { return nil }
        let value = String(self[captureRange]).trimmingCharacters(in: .whitespacesAndNewlines)
        return value.isEmpty ? nil : value
    }

    func matchesRegex(_ pattern: String, options: NSRegularExpression.Options = []) -> Bool {
        guard let regex = try? NSRegularExpression(pattern: pattern, options: options) else { return false }
        return regex.firstMatch(in: self, range: fullRange) != nil
    }
}

private extension NSRegularExpression {
    func matches(_ value: String) -> Bool {
        firstMatch(in: value, range: value.fullRange) != nil
    }
}

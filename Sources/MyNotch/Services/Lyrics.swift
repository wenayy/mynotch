import Foundation
import Observation

/// Words for the song that's playing, from lrclib.net (free, no account). Asked only while the
/// music tab is open, and only with the song's name, artist and length.
@Observable
final class LyricsService {
    static let shared = LyricsService()

    /// `text` is empty where nobody sings.
    struct Line: Identifiable, Equatable { var id: Int; var at: Double; var text: String }
    enum State: Equatable {
        case none, loading
        /// Might be a video rather than a song: its title isn't sent anywhere until you say so.
        case ask
        case synced([Line]), plain(String)
        var found: Bool { switch self { case .synced, .plain: true; default: false } }
    }

    struct Song: Hashable {
        var title: String, artist: String, album: String, duration: Double
        /// Music has an album. A web video usually doesn't.
        var isMusic: Bool { !album.isEmpty && !artist.isEmpty }
        var maybeMusic: Bool { duration > 45 && duration < 1200 && (!artist.isEmpty || title.contains(" - ")) }
    }

    private(set) var state = State.none
    @ObservationIgnored private var song: Song?
    @ObservationIgnored var cache: [Song: State] = [:]
    @ObservationIgnored private let session: URLSession = {
        let c = URLSessionConfiguration.ephemeral
        c.timeoutIntervalForRequest = 10
        return URLSession(configuration: c)
    }()

    /// Runs in the view's task, so closing the notch or a new song cancels it.
    @MainActor func load(_ s: Song, asked: Bool = false) async {
        song = s
        if let known = cache[s] { state = known; return }
        guard s.isMusic || (asked && s.maybeMusic) else { state = s.maybeMusic ? .ask : .none; return }
        state = .loading
        do {
            // Skipping through songs, or an album that arrives a moment after the title.
            try await Task.sleep(for: .milliseconds(asked ? 0 : 350))
            var found = State.none
            for q in Self.queries(s) {
                found = Self.pick(try await ask(q), for: s)
                if found.found { break }
            }
            if cache.count > 60 { cache.removeAll() }
            cache[s] = found
            if song == s { state = found }
        } catch { if song == s { state = .none } }        // offline: not remembered, so opening the tab again tries again
    }

    private func ask(_ q: [URLQueryItem]) async throws -> [Entry] {
        var u = URLComponents(string: "https://lrclib.net/api/search")!
        u.queryItems = q
        // "+" is a space to the server unless it's escaped.
        u.percentEncodedQuery = u.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
        let (d, r) = try await session.data(from: u.url!)
        guard (r as? HTTPURLResponse)?.statusCode == 200, d.count < 4_000_000 else { throw URLError(.badServerResponse) }
        return try JSONDecoder().decode([Entry].self, from: d)
    }

    // MARK: Matching

    struct Entry: Decodable { var trackName: String?; var duration: Double?; var instrumental: Bool?; var plainLyrics: String?; var syncedLyrics: String? }

    static func queries(_ s: Song) -> [[URLQueryItem]] {
        var title = s.title, artist = s.artist
        if !s.isMusic, let dash = title.range(of: " - ") {       // "Artist - Song (Official Video)"
            artist = String(title[..<dash.lowerBound]); title = String(title[dash.upperBound...])
        }
        title = clean(title); artist = mainArtist(artist)
        guard !title.isEmpty else { return [] }
        return [[.init(name: "track_name", value: title), .init(name: "artist_name", value: artist)], [.init(name: "q", value: "\(title) \(artist)")]]
    }

    /// Without "(feat. …)", "[Official Video]", "- Remastered 2011".
    static func clean(_ t: String) -> String {
        t.replacingOccurrences(of: #"(?i)\s*[\(\[][^\)\]]*\b(official|video|audio|lyrics?|lyrical|remaster(ed)?|feat|ft|with|from|visuali[sz]er|hd|4k|version|edit)\b[^\)\]]*[\)\]]"#, with: "", options: .regularExpression)
            .replacingOccurrences(of: #"(?i)\s+-\s+.*\b(remaster(ed)?|version|edit|single)\b.*$"#, with: "", options: .regularExpression)
            .replacingOccurrences(of: #"(?i)\s+(feat|ft)\.?\s.*$"#, with: "", options: .regularExpression)
            .components(separatedBy: " | ")[0].trimmingCharacters(in: .whitespaces)
    }

    /// The first of several: every app joins them differently, and one is enough to find the song.
    static func mainArtist(_ a: String) -> String {
        let first = a.replacingOccurrences(of: #"(?i)\s+-\s+topic$|vevo$"#, with: "", options: .regularExpression)
            .replacingOccurrences(of: #"(?i)\s*(,|;|&|/|\band\b|\bx\b|\bfeat\b|\bft\b|\bwith\b).*$"#, with: "", options: .regularExpression).trimmingCharacters(in: .whitespaces)
        return first.isEmpty ? a : first
    }

    /// Timed words only fit the same recording. Untimed ones forgive another cut of it.
    static func pick(_ all: [Entry], for s: Song) -> State {
        let title = plainText(clean(s.isMusic ? s.title : s.title.components(separatedBy: " - ").last ?? s.title))
        let near = all.filter { e in e.instrumental != true && e.trackName.map { let t = plainText($0); return !t.isEmpty && (t.contains(title) || title.contains(t)) } ?? false }
            .map { ($0, s.duration > 0 ? abs(($0.duration ?? 0) - s.duration) : 0) }.sorted { $0.1 < $1.1 }
        for (e, off) in near where off <= 3 { if let l = e.syncedLyrics.map(parse), l.count > 2 { return .synced(l) } }
        for (e, off) in near where off <= 40 { if let p = e.plainLyrics?.trimmingCharacters(in: .whitespacesAndNewlines), !p.isEmpty { return .plain(p) } }
        return .none
    }
    private static func plainText(_ s: String) -> String { s.folding(options: [.caseInsensitive, .diacriticInsensitive, .widthInsensitive], locale: nil).filter { $0.isLetter || $0.isNumber } }

    /// LRC: "[01:23.45] words", sometimes with several times for a repeated line.
    static func parse(_ lrc: String) -> [Line] {
        var out: [(Double, String)] = [], shift = 0.0
        for raw in lrc.split(whereSeparator: \.isNewline) {
            var rest = Substring(raw.trimmingCharacters(in: .whitespaces)), times: [Double] = []
            while rest.hasPrefix("["), let end = rest.firstIndex(of: "]") {
                let tag = rest[rest.index(after: rest.startIndex)..<end], parts = tag.split(separator: ":")
                if parts.count == 2, let m = Double(parts[0]), let sec = Double(parts[1]), m >= 0, sec >= 0 { times.append(m * 60 + sec) }
                else if parts.count == 2, parts[0].lowercased() == "offset", let ms = Double(parts[1].trimmingCharacters(in: .whitespaces)) { shift = ms / 1000 }
                else if times.isEmpty { break }
                rest = rest[rest.index(after: end)...]
            }
            let words = rest.replacingOccurrences(of: #"<\d+:\d+(\.\d+)?>"#, with: "", options: .regularExpression).trimmingCharacters(in: .whitespaces)
            for t in times { out.append((max(0, t - shift), words)) }
        }
        out.sort { $0.0 < $1.0 }
        if let first = out.first, first.0 > 4, !first.1.isEmpty { out.insert((0, ""), at: 0) }     // the intro
        // Short breaths don't need a sign, only real gaps do.
        out = out.enumerated().filter { i, l in !l.1.isEmpty || (i + 1 < out.count && out[i + 1].0 - l.0 > 4) }.map(\.element)
        return out.enumerated().map { Line(id: $0, at: $1.0, text: $1.1) }
    }
}

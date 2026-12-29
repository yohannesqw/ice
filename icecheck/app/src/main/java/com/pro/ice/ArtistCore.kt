package com.pro.ice

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.Normalizer

/**
 * ICE Artist Intelligence (v2.14) — pure core logic.
 *
 * No Android dependencies (org.json only) so every parser, matcher and
 * merger here is unit-testable on a bare JVM classpath. Network and
 * storage live in ArtistStore.kt.
 *
 * Provider shapes:
 *  - MusicBrainz WS/2 JSON (search / artist lookup / release-group browse).
 *    musicbrainz.org returned {"error":"server busy"} from the build
 *    environment on 2026-12-28, so these parsers follow the documented
 *    WS/2 shape and are fixture-tested; they also treat an "error"
 *    payload as "no data" instead of crashing.
 *  - Wikidata wbgetentities (verified live 2026-12-28, Mulatu Astatke
 *    Q382901: labels en/am, P18 image, P569 birth, P27/P19/P136/P1303/
 *    P264 entity claims, enwiki/amwiki sitelinks).
 *  - Wikipedia REST page summary (verified live 2026-12-28: title,
 *    description, extract, wikibase_item, thumbnail, content_urls).
 */

data class ArtistRelease(
    val title: String,
    val type: String,
    val year: Int = 0,
    val mbid: String = "",
    val localAlbum: String = "",
    val localTrackCount: Int = 0
)

data class RelatedArtist(
    val name: String,
    val relation: String,
    val artistId: String = ""
)

data class ArtistSource(
    val provider: String,
    val url: String,
    val license: String = "",
    val attribution: String = "",
    val retrievedAt: Long = 0
)

data class ArtistProfile(
    val id: String,
    val displayName: String,
    val sortName: String = "",
    val aliases: List<String> = emptyList(),
    val type: String = "",
    val country: String = "",
    val city: String = "",
    val birthDate: String = "",
    val deathDate: String = "",
    val formationDate: String = "",
    val activeYears: String = "",
    val genres: List<String> = emptyList(),
    val styles: List<String> = emptyList(),
    val instruments: List<String> = emptyList(),
    val languages: List<String> = emptyList(),
    val labels: List<String> = emptyList(),
    val biography: String = "",
    val shortBio: String = "",
    val website: String = "",
    val socialLinks: Map<String, String> = emptyMap(),
    val notes: String = "",
    val musicBrainzId: String = "",
    val wikidataId: String = "",
    val wikipediaTitle: String = "",
    val wikipediaLang: String = "",
    /** Local permanent artwork file name (e.g. "artist-<id>.jpg"), or a
     *  "commons:<filename>" marker before the portrait is downloaded. */
    val portraitFile: String = "",
    val galleryFiles: List<String> = emptyList(),
    val discography: List<ArtistRelease> = emptyList(),
    val related: List<RelatedArtist> = emptyList(),
    val sources: List<ArtistSource> = emptyList(),
    /** not-downloaded | partial | downloaded | manual |
     *  update-available | review */
    val status: String = "not-downloaded",
    /** Property names the user edited by hand; merges never overwrite
     *  these (e.g. "displayName", "biography", "portraitFile"). */
    val userEditedFields: Set<String> = emptySet(),
    val localTrackCount: Int = 0,
    val localAlbumCount: Int = 0,
    val lastUpdatedAt: Long = 0,
    val lastCheckedAt: Long = 0,
    val version: Int = 1,
    /** JSON of the uncertain MusicBrainz candidate awaiting review. */
    val reviewCandidateJson: String = ""
)

data class MbCandidate(
    val id: String,
    val name: String,
    val score: Int = 0,
    val type: String = "",
    val country: String = "",
    val aliases: List<String> = emptyList(),
    val disambiguation: String = "",
    val beginYear: Int = 0
)

object ArtistCore {

    /** At or above this confidence a match may be applied automatically. */
    const val AUTO_APPLY_THRESHOLD = 0.72

    /** Between this and [AUTO_APPLY_THRESHOLD] the match needs review. */
    const val REVIEW_THRESHOLD = 0.45

    /** MusicBrainz asks for at most one request per second per client. */
    const val MUSICBRAINZ_MIN_GAP_MS = 1100L

    // ------------------------------------------------------------------
    // Artist-name splitting (conservative: never break a band name)
    // ------------------------------------------------------------------

    private val unknownNames = setOf(
        "", "unknown", "unknown artist", "<unknown>", "various artists",
        "various", "va", "no artist", "artist unknown"
    )

    private val bracketFeat = Regex(
        """[\(\[]\s*(?:feat\.?|ft\.?|featuring)\s+([^\)\]]+)[\)\]]""",
        RegexOption.IGNORE_CASE
    )
    private val trailingFeat = Regex(
        """\s+(?:feat\.?|ft\.?|featuring)\s+(.+)$""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Split a raw artist tag into individual artists.
     *
     * Splits on feat./ft./featuring markers (bracketed or trailing), on
     * ';' and on spaced ' / '. Deliberately does NOT split on plain '&'
     * or commas: "Simon & Garfunkel" and "Earth, Wind & Fire" are single
     * acts, and guessing wrong would fragment their profiles. Inside a
     * featuring segment, commas/'&'/'and' do separate guest artists.
     * Unknown-artist placeholders yield an empty list.
     */
    fun splitArtists(raw: String): List<String> {
        var main = raw.trim().trim('"', '\'').trim()
        if (normalizeName(main) in unknownNames) return emptyList()
        val guests = ArrayList<String>()
        // Bracketed featuring segments anywhere in the string.
        main = bracketFeat.replace(main) { match ->
            guests += splitGuestSegment(match.groupValues[1])
            " "
        }.trim()
        // Trailing unbracketed featuring segment.
        trailingFeat.find(main)?.let { match ->
            guests += splitGuestSegment(match.groupValues[1])
            main = main.substring(0, match.range.first).trim()
        }
        val primaries = main.split(';')
            .flatMap { it.split(" / ") }
            .map { cleanName(it) }
            .filter { it.isNotEmpty() && normalizeName(it) !in unknownNames }
        val seen = HashSet<String>()
        val out = ArrayList<String>()
        for (name in primaries + guests) {
            val key = normalizeName(name)
            if (key.isNotEmpty() && seen.add(key)) out += name
        }
        return out
    }

    private fun splitGuestSegment(segment: String): List<String> =
        segment.split(';', ',')
            .flatMap { it.split(" / ") }
            .flatMap { it.split(Regex("""\s+&\s+""")) }
            .flatMap { it.split(Regex("""\s+and\s+""", RegexOption.IGNORE_CASE)) }
            .map { cleanName(it) }
            .filter { it.isNotEmpty() && normalizeName(it) !in unknownNames }

    private fun cleanName(name: String): String =
        name.trim().trim('"', '\'', '(', ')', '[', ']', '-', '–', '—')
            .replace(Regex("""\s+"""), " ").trim()

    // ------------------------------------------------------------------
    // Normalization / identity
    // ------------------------------------------------------------------

    /**
     * Matching-normal form: lowercase, Latin diacritics stripped,
     * punctuation removed, leading "the" dropped, '&' read as "and",
     * Arabic vowel marks/tatweel removed and alef forms folded.
     * Ethiopic and Arabic letters themselves are preserved.
     */
    fun normalizeName(name: String): String {
        var s = name.trim().lowercase()
        s = s.replace("&", " and ")
        // Apostrophes join rather than split: O'Brien -> obrien, and the
        // Ethiopic transliterator's ejective mark (t') folds to t.
        s = s.replace("'", "").replace("’", "")
        // Arabic: strip harakat/tatweel, fold alef/ya/ta-marbuta variants.
        s = s.filterNot { it in 'ً'..'ٟ' || it == 'ٰ' || it == 'ـ' }
        s = s.map { c ->
            when (c) {
                'إ', 'أ', 'آ', 'ٱ' -> 'ا'
                'ى' -> 'ي'
                'ة' -> 'ه'
                'ؤ' -> 'و'
                'ئ' -> 'ي'
                else -> c
            }
        }.joinToString("")
        // Strip Latin combining diacritics (é -> e). Ethiopic syllables
        // have no canonical decomposition, so they pass through intact.
        s = Normalizer.normalize(s, Normalizer.Form.NFD)
            .filterNot { Character.getType(it) == Character.NON_SPACING_MARK.toInt() }
        s = s.map { c -> if (c.isLetterOrDigit() || c.isWhitespace()) c else ' ' }
            .joinToString("")
        s = s.replace(Regex("""\s+"""), " ").trim()
        if (s.startsWith("the ") && s.length > 4) s = s.substring(4)
        return s
    }

    /**
     * Cross-script matching key: Ethiopic names are transliterated to
     * Latin (via [EthiopicTransliterator]) before normalization, so
     * "ሙላቱ አስታጥቄ" and "Mulatu Astatke" land in the same key space.
     */
    fun matchKey(name: String): String =
        if (EthiopicTransliterator.containsEthiopic(name)) {
            normalizeName(EthiopicTransliterator.toLatin(name))
        } else {
            normalizeName(name)
        }

    /** Consonant skeleton of the match key; tolerant of the vowel
     *  differences transliteration introduces (astatke ~ asitat'iqe). */
    fun skeletonKey(name: String): String {
        val key = matchKey(name).replace("'", "")
        val out = StringBuilder()
        for ((i, c) in key.withIndex()) {
            when {
                c == ' ' -> out.append(c)
                c in "aeiou" && i > 0 && key[i - 1] != ' ' -> Unit // drop inner vowels
                else -> out.append(c)
            }
        }
        return out.toString().replace(Regex("""(.)\1+"""), "$1").trim()
    }

    /**
     * Stable profile id: readable slug from the match key plus a short
     * hash of the normalized name, so spelling variants of one artist
     * share an id and distinct artists never collide on slug alone.
     */
    fun artistIdFor(name: String): String {
        val normalized = normalizeName(name)
        val slugSource = matchKey(name)
        val slug = slugSource.split(' ')
            .map { word -> word.filter { it in 'a'..'z' || it in '0'..'9' } }
            .filter { it.isNotEmpty() }
            .joinToString("-")
            .take(40).trim('-')
        val hash = sha256Hex(normalized.ifBlank { name.trim().lowercase() })
            .substring(0, 8)
        return if (slug.isEmpty()) "artist-$hash" else "$slug-$hash"
    }

    private fun sha256Hex(text: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    // ------------------------------------------------------------------
    // Match confidence
    // ------------------------------------------------------------------

    /**
     * Confidence 0..1 that [candidate] is the artist named [query].
     * Exact normalized name/alias matches score high; cross-script
     * (transliteration/skeleton) matches score slightly lower; a
     * genuinely different name is capped below [REVIEW_THRESHOLD] no
     * matter how high the MusicBrainz search score is, so the wrong
     * artist is never auto-applied. Local genre/album overlap with the
     * candidate's disambiguation/aliases adds a small bonus.
     */
    fun confidence(
        query: String,
        candidate: MbCandidate,
        localGenres: List<String> = emptyList(),
        localAlbums: List<String> = emptyList()
    ): Double {
        val q = normalizeName(query)
        if (q.isEmpty() || candidate.name.isBlank()) return 0.0
        var nameScore = nameSimilarity(query, candidate.name)
        for (alias in candidate.aliases) {
            // An exact alias hit is nearly as strong as an exact name hit.
            val aliasScore = nameSimilarity(query, alias)
            val weighted = if (aliasScore >= 0.99) 0.97 else aliasScore * 0.95
            if (weighted > nameScore) nameScore = weighted
        }
        var total = 0.75 * nameScore + 0.25 * (candidate.score.coerceIn(0, 100) / 100.0)
        val haystack = normalizeName(
            candidate.disambiguation + " " + candidate.aliases.joinToString(" ")
        )
        if (localAlbums.any { it.isNotBlank() && haystack.contains(normalizeName(it)) }) {
            total += 0.05
        }
        if (localGenres.any {
                it.isNotBlank() && haystack.contains(normalizeName(it))
            }
        ) {
            total += 0.03
        }
        // Wrong-artist guard: a name that does not resemble the query at
        // all can never reach the review band on search score alone.
        if (nameScore < 0.60) total = minOf(total, REVIEW_THRESHOLD - 0.01)
        return total.coerceIn(0.0, 0.99)
    }

    /** 1.0 exact, ~0.95 cross-script exact, else similarity ratio. */
    fun nameSimilarity(a: String, b: String): Double {
        val na = normalizeName(a)
        val nb = normalizeName(b)
        if (na.isEmpty() || nb.isEmpty()) return 0.0
        if (na == nb) return 1.0
        val ka = matchKey(a)
        val kb = matchKey(b)
        if (ka == kb) return 0.95
        if (skeletonKey(a) == skeletonKey(b)) return 0.88
        val ratio = maxOf(
            levenshteinRatio(ka, kb),
            tokenSimilarity(ka, kb),
            levenshteinRatio(skeletonKey(a), skeletonKey(b)) * 0.92
        )
        return ratio.coerceIn(0.0, 0.94)
    }

    private fun tokenSimilarity(a: String, b: String): Double {
        val ta = a.split(' ').filter { it.isNotEmpty() }.toSet()
        val tb = b.split(' ').filter { it.isNotEmpty() }.toSet()
        if (ta.isEmpty() || tb.isEmpty()) return 0.0
        val intersection = ta.intersect(tb).size.toDouble()
        return 2.0 * intersection / (ta.size + tb.size)
    }

    private fun levenshteinRatio(a: String, b: String): Double {
        if (a == b) return 1.0
        val maxLen = maxOf(a.length, b.length)
        if (maxLen == 0) return 0.0
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            val tmp = prev; prev = cur; cur = tmp
        }
        return 1.0 - prev[b.length].toDouble() / maxLen
    }

    /** Milliseconds to wait before the next rate-limited request. */
    fun nextAllowedMs(lastMs: Long, nowMs: Long, minGapMs: Long = 1100): Long =
        if (lastMs <= 0L) 0L else maxOf(0L, lastMs + minGapMs - nowMs)

    // ------------------------------------------------------------------
    // MusicBrainz parsers (documented WS/2 JSON shape)
    // ------------------------------------------------------------------

    private fun jsonOrNull(json: String): JSONObject? = try {
        val obj = JSONObject(json)
        if (obj.has("error")) null else obj
    } catch (_: Exception) {
        null
    }

    private fun JSONObject.str(key: String): String =
        if (isNull(key)) "" else optString(key, "").trim()

    private fun JSONArray?.objects(): List<JSONObject> {
        if (this == null) return emptyList()
        val out = ArrayList<JSONObject>(length())
        for (i in 0 until length()) optJSONObject(i)?.let { out += it }
        return out
    }

    private fun yearOf(date: String): Int =
        date.take(4).toIntOrNull() ?: 0

    fun parseMusicBrainzSearch(json: String): List<MbCandidate> {
        val root = jsonOrNull(json) ?: return emptyList()
        return root.optJSONArray("artists").objects().mapNotNull { artist ->
            val name = artist.str("name")
            val id = artist.str("id")
            if (name.isEmpty() || id.isEmpty()) return@mapNotNull null
            MbCandidate(
                id = id,
                name = name,
                score = artist.optInt("score", 0),
                type = artist.str("type"),
                country = artist.str("country"),
                aliases = artist.optJSONArray("aliases").objects()
                    .map { it.str("name") }.filter { it.isNotEmpty() }
                    .distinct(),
                disambiguation = artist.str("disambiguation"),
                beginYear = yearOf(
                    artist.optJSONObject("life-span")?.str("begin") ?: ""
                )
            )
        }
    }

    /**
     * Apply a MusicBrainz artist lookup
     * (inc=aliases+genres+tags+url-rels+artist-rels) onto [base].
     * Fresh provider values win here; [mergeProfiles] is what protects
     * user edits afterwards.
     */
    fun parseMusicBrainzArtist(json: String, base: ArtistProfile): ArtistProfile {
        val root = jsonOrNull(json) ?: return base
        val name = root.str("name")
        val type = root.str("type")
        val lifeSpan = root.optJSONObject("life-span")
        val begin = lifeSpan?.str("begin") ?: ""
        val end = lifeSpan?.str("end") ?: ""
        val ended = lifeSpan?.optBoolean("ended", false) == true
        val isGroup = type.equals("Group", true) ||
            type.equals("Orchestra", true) || type.equals("Choir", true)
        val aliases = (base.aliases + root.optJSONArray("aliases").objects()
            .map { it.str("name") })
            .filter { it.isNotEmpty() && normalizeName(it) != normalizeName(name) }
            .distinctBy { normalizeName(it) }
        val genres = root.optJSONArray("genres").objects()
            .sortedByDescending { it.optInt("count", 0) }
            .map { it.str("name") }.filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
        val genreKeys = genres.map { it.lowercase() }.toSet()
        val styles = root.optJSONArray("tags").objects()
            .sortedByDescending { it.optInt("count", 0) }
            .map { it.str("name") }
            .filter { it.isNotEmpty() && it.lowercase() !in genreKeys }
            .distinctBy { it.lowercase() }.take(12)

        var website = base.website
        var wikidataId = base.wikidataId
        var wikipediaTitle = base.wikipediaTitle
        var wikipediaLang = base.wikipediaLang
        val social = LinkedHashMap(base.socialLinks)
        val related = ArrayList<RelatedArtist>()
        for (rel in root.optJSONArray("relations").objects()) {
            val relType = rel.str("type")
            when (rel.str("target-type")) {
                "url" -> {
                    val url = rel.optJSONObject("url")?.str("resource") ?: ""
                    if (url.isEmpty()) continue
                    when {
                        relType == "official homepage" -> website = url
                        url.contains("wikidata.org") ->
                            wikidataId = url.substringAfterLast('/').substringBefore('#')
                        url.contains("wikipedia.org/wiki/") -> {
                            wikipediaLang = url.substringAfter("://")
                                .substringBefore('.')
                            wikipediaTitle = url.substringAfter("/wiki/")
                                .substringBefore('#')
                                .replace('_', ' ')
                        }
                        else -> socialKeyFor(url, relType)?.let { social[it] = url }
                    }
                }
                "artist" -> {
                    val other = rel.optJSONObject("artist") ?: continue
                    val otherName = other.str("name")
                    if (otherName.isEmpty()) continue
                    val direction = rel.str("direction")
                    val label = when {
                        relType == "member of band" && direction == "backward" ->
                            "Member"
                        relType == "member of band" -> "Member of"
                        relType == "collaboration" -> "Collaborator"
                        relType == "sibling" -> "Sibling"
                        relType == "parent" && direction == "backward" -> "Child"
                        relType == "parent" -> "Parent"
                        relType == "married" -> "Spouse"
                        relType == "teacher" && direction == "backward" -> "Student of"
                        relType == "teacher" -> "Teacher of"
                        else -> relType.replaceFirstChar { it.uppercase() }
                    }
                    related += RelatedArtist(otherName, label, artistIdFor(otherName))
                }
            }
        }
        val activeYears = when {
            begin.isEmpty() -> base.activeYears
            end.isNotEmpty() -> "${yearOf(begin)}–${yearOf(end)}"
            ended -> "${yearOf(begin)}–"
            else -> "${yearOf(begin)}–present"
        }
        return base.copy(
            displayName = name.ifEmpty { base.displayName },
            sortName = root.str("sort-name").ifEmpty { base.sortName },
            aliases = aliases,
            type = type.ifEmpty { base.type },
            country = root.optJSONObject("area")?.str("name")
                ?.ifEmpty { null } ?: root.str("country").ifEmpty { base.country },
            city = root.optJSONObject("begin-area")?.str("name")
                ?.ifEmpty { null } ?: base.city,
            birthDate = if (!isGroup && begin.isNotEmpty()) begin else base.birthDate,
            deathDate = if (!isGroup && end.isNotEmpty()) end else base.deathDate,
            formationDate = if (isGroup && begin.isNotEmpty()) begin
                else base.formationDate,
            activeYears = activeYears,
            genres = genres.ifEmpty { base.genres },
            styles = styles.ifEmpty { base.styles },
            website = website,
            socialLinks = social,
            musicBrainzId = root.str("id").ifEmpty { base.musicBrainzId },
            wikidataId = wikidataId,
            wikipediaTitle = wikipediaTitle,
            wikipediaLang = wikipediaLang,
            related = related.ifEmpty { base.related }
                .distinctBy { normalizeName(it.name) + "|" + it.relation }
        )
    }

    private fun socialKeyFor(url: String, relType: String): String? {
        val host = url.substringAfter("://", url).substringBefore('/')
            .removePrefix("www.").lowercase()
        return when {
            "twitter.com" in host || "x.com" == host -> "Twitter"
            "instagram.com" in host -> "Instagram"
            "facebook.com" in host -> "Facebook"
            "youtube.com" in host || "youtu.be" in host -> "YouTube"
            "spotify.com" in host -> "Spotify"
            "bandcamp.com" in host -> "Bandcamp"
            "soundcloud.com" in host -> "SoundCloud"
            "music.apple.com" in host -> "Apple Music"
            "deezer.com" in host -> "Deezer"
            "tidal.com" in host -> "Tidal"
            "discogs.com" in host -> "Discogs"
            "allmusic.com" in host -> "AllMusic"
            relType in setOf("social network", "streaming", "free streaming") ->
                host.substringBefore('.').replaceFirstChar { it.uppercase() }
            else -> null
        }
    }

    fun parseReleaseGroups(json: String): List<ArtistRelease> {
        val root = jsonOrNull(json) ?: return emptyList()
        return root.optJSONArray("release-groups").objects().mapNotNull { group ->
            val title = group.str("title")
            if (title.isEmpty()) return@mapNotNull null
            val primary = group.str("primary-type")
            val secondary = group.optJSONArray("secondary-types")
                ?.let { arr -> (0 until arr.length()).map { arr.optString(it) } }
                ?: emptyList()
            val type = (listOf(primary) + secondary)
                .filter { it.isNotEmpty() }.joinToString(" / ")
                .ifEmpty { "Release" }
            ArtistRelease(
                title = title,
                type = type,
                year = yearOf(group.str("first-release-date")),
                mbid = group.str("id")
            )
        }.distinctBy { normalizeName(it.title) + "|" + it.type + "|" + it.year }
            .sortedWith(compareByDescending<ArtistRelease> { it.year }
                .thenBy { it.title.lowercase() })
    }

    /** Mark releases the user already owns locally (album name -> tracks). */
    fun matchDiscography(
        releases: List<ArtistRelease>,
        localAlbums: Map<String, Int>
    ): List<ArtistRelease> {
        if (localAlbums.isEmpty()) return releases
        val byKey = HashMap<String, Pair<String, Int>>()
        for ((album, count) in localAlbums) {
            byKey[albumKey(album)] = album to count
        }
        return releases.map { release ->
            val hit = byKey[albumKey(release.title)]
            if (hit == null) release
            else release.copy(localAlbum = hit.first, localTrackCount = hit.second)
        }
    }

    /** Album matching key: normalized, edition suffixes stripped. */
    private fun albumKey(title: String): String {
        var s = title
        s = s.replace(
            Regex(
                """[\(\[][^\)\]]*(deluxe|remaster|expanded|anniversary|edition|bonus|explicit|clean)[^\)\]]*[\)\]]""",
                RegexOption.IGNORE_CASE
            ), " "
        )
        s = s.substringBefore(" - ")
        return normalizeName(s)
    }

    // ------------------------------------------------------------------
    // Wikidata / Wikipedia parsers (verified live 2026-12-28)
    // ------------------------------------------------------------------

    /** Entity ids referenced by claims whose labels we display
     *  (country, birthplace, genre, instrument, label, language). */
    fun wikidataReferencedIds(json: String, qid: String): List<String> {
        val entity = wikidataEntity(json, qid) ?: return emptyList()
        val claims = entity.optJSONObject("claims") ?: return emptyList()
        val ids = LinkedHashSet<String>()
        for (property in listOf("P27", "P19", "P136", "P1303", "P264", "P1412")) {
            for (claim in claims.optJSONArray(property).objects()) {
                claimEntityId(claim)?.let { ids += it }
            }
        }
        return ids.toList()
    }

    private fun wikidataEntity(json: String, qid: String): JSONObject? {
        val root = jsonOrNull(json) ?: return null
        val entities = root.optJSONObject("entities") ?: return null
        return entities.optJSONObject(qid)
            ?: entities.keys().asSequence().firstOrNull()
                ?.let { entities.optJSONObject(it) }
    }

    private fun claimValue(claim: JSONObject): JSONObject? =
        claim.optJSONObject("mainsnak")?.optJSONObject("datavalue")

    private fun claimEntityId(claim: JSONObject): String? =
        claimValue(claim)?.optJSONObject("value")?.str("id")?.ifEmpty { null }

    private fun claimString(claim: JSONObject): String =
        claimValue(claim)?.let { if (it.isNull("value")) "" else it.optString("value") }
            ?: ""

    private fun claimDate(claim: JSONObject): String {
        val value = claimValue(claim)?.optJSONObject("value") ?: return ""
        val time = value.str("time").removePrefix("+")
        val precision = value.optInt("precision", 11)
        return when {
            precision >= 11 && time.length >= 10 -> time.substring(0, 10)
            precision == 10 && time.length >= 7 -> time.substring(0, 7)
            time.length >= 4 -> time.substring(0, 4)
            else -> ""
        }
    }

    fun parseWikidataEntity(
        json: String,
        qid: String,
        base: ArtistProfile
    ): ArtistProfile = parseWikidataEntity(json, qid, base, emptyMap())

    /**
     * Apply a wbgetentities response onto [base]. [labels] maps claim
     * target QIDs to display labels (resolved by the store in one extra
     * request); without labels those fields stay blank rather than
     * showing raw QIDs. P18 becomes a "commons:<filename>" portrait
     * marker when no local portrait exists yet.
     */
    fun parseWikidataEntity(
        json: String,
        qid: String,
        base: ArtistProfile,
        labels: Map<String, String>
    ): ArtistProfile {
        val entity = wikidataEntity(json, qid) ?: return base
        val claims = entity.optJSONObject("claims") ?: JSONObject()
        fun claimsOf(property: String) = claims.optJSONArray(property).objects()
        fun labelOf(property: String): String =
            claimsOf(property).firstNotNullOfOrNull { claim ->
                claimEntityId(claim)?.let { labels[it] }
            } ?: ""
        fun labelsOf(property: String): List<String> =
            claimsOf(property).mapNotNull { claim ->
                claimEntityId(claim)?.let { labels[it] }
            }.distinct()

        val entityLabels = entity.optJSONObject("labels")
        val labelNames = listOf("en", "am").mapNotNull { lang ->
            entityLabels?.optJSONObject(lang)?.str("value")?.ifEmpty { null }
        }
        val aliasNames = ArrayList<String>()
        entity.optJSONObject("aliases")?.let { aliases ->
            for (lang in listOf("en", "am")) {
                for (alias in aliases.optJSONArray(lang).objects()) {
                    alias.str("value").takeIf { it.isNotEmpty() }
                        ?.let { aliasNames += it }
                }
            }
        }
        val aliases = (base.aliases + labelNames + aliasNames)
            .filter {
                it.isNotEmpty() &&
                    normalizeName(it) != normalizeName(base.displayName)
            }
            .distinctBy { normalizeName(it) }

        val description = entity.optJSONObject("descriptions")
            ?.optJSONObject("en")?.str("value") ?: ""
        val sitelinks = entity.optJSONObject("sitelinks")
        fun sitelink(site: String): String =
            sitelinks?.optJSONObject(site)?.str("title") ?: ""
        // Prefer English Wikipedia, then Amharic, then any other wiki.
        var wikiTitle = sitelink("enwiki")
        var wikiLang = if (wikiTitle.isNotEmpty()) "en" else ""
        if (wikiTitle.isEmpty()) {
            wikiTitle = sitelink("amwiki")
            if (wikiTitle.isNotEmpty()) wikiLang = "am"
        }
        if (wikiTitle.isEmpty() && sitelinks != null) {
            val site = sitelinks.keys().asSequence()
                .firstOrNull { it.endsWith("wiki") && it != "commonswiki" }
            if (site != null) {
                wikiTitle = sitelink(site)
                wikiLang = site.removeSuffix("wiki")
            }
        }

        val social = LinkedHashMap(base.socialLinks)
        claimsOf("P2002").firstOrNull()?.let {
            claimString(it).takeIf { v -> v.isNotEmpty() }
                ?.let { v -> social["Twitter"] = "https://twitter.com/$v" }
        }
        claimsOf("P2003").firstOrNull()?.let {
            claimString(it).takeIf { v -> v.isNotEmpty() }
                ?.let { v -> social["Instagram"] = "https://instagram.com/$v" }
        }
        claimsOf("P2013").firstOrNull()?.let {
            claimString(it).takeIf { v -> v.isNotEmpty() }
                ?.let { v -> social["Facebook"] = "https://facebook.com/$v" }
        }
        claimsOf("P2397").firstOrNull()?.let {
            claimString(it).takeIf { v -> v.isNotEmpty() }
                ?.let { v -> social["YouTube"] = "https://youtube.com/channel/$v" }
        }
        claimsOf("P1902").firstOrNull()?.let {
            claimString(it).takeIf { v -> v.isNotEmpty() }
                ?.let { v -> social["Spotify"] = "https://open.spotify.com/artist/$v" }
        }

        val imageFile = claimsOf("P18").firstOrNull()
            ?.let { claimString(it) } ?: ""
        val portrait = when {
            base.portraitFile.isNotEmpty() &&
                !base.portraitFile.startsWith("commons:") -> base.portraitFile
            imageFile.isNotEmpty() -> "commons:$imageFile"
            else -> base.portraitFile
        }
        val birth = claimsOf("P569").firstOrNull()?.let { claimDate(it) } ?: ""
        val death = claimsOf("P570").firstOrNull()?.let { claimDate(it) } ?: ""
        val formation = claimsOf("P571").firstOrNull()?.let { claimDate(it) } ?: ""
        val genres = labelsOf("P136")
        return base.copy(
            aliases = aliases,
            country = labelOf("P27").ifEmpty { base.country },
            city = labelOf("P19").ifEmpty { base.city },
            birthDate = birth.ifEmpty { base.birthDate },
            deathDate = death.ifEmpty { base.deathDate },
            formationDate = formation.ifEmpty { base.formationDate },
            genres = (base.genres + genres).distinctBy { it.lowercase() },
            instruments = (base.instruments + labelsOf("P1303"))
                .distinctBy { it.lowercase() },
            languages = (base.languages + labelsOf("P1412"))
                .distinctBy { it.lowercase() },
            labels = (base.labels + labelsOf("P264"))
                .distinctBy { it.lowercase() },
            shortBio = base.shortBio.ifEmpty { description },
            website = claimsOf("P856").firstOrNull()
                ?.let { claimString(it) }?.ifEmpty { null } ?: base.website,
            socialLinks = social,
            musicBrainzId = claimsOf("P434").firstOrNull()
                ?.let { claimString(it) }?.ifEmpty { null }
                ?: base.musicBrainzId,
            wikidataId = entity.str("id").ifEmpty { qid },
            wikipediaTitle = wikiTitle.ifEmpty { base.wikipediaTitle },
            wikipediaLang = wikiLang.ifEmpty { base.wikipediaLang },
            portraitFile = portrait
        )
    }

    /** Commons category (P373) for gallery lookup, or "". */
    fun wikidataCommonsCategory(json: String, qid: String): String {
        val entity = wikidataEntity(json, qid) ?: return ""
        val claims = entity.optJSONObject("claims") ?: return ""
        return claims.optJSONArray("P373").objects().firstOrNull()
            ?.let { claimString(it) } ?: ""
    }

    /** Direct thumbnail URL for a Commons file at the given width. */
    fun commonsImageUrl(filename: String, widthPx: Int): String {
        val encoded = URLEncoder.encode(filename.replace(' ', '_'), "UTF-8")
            .replace("+", "%20")
        return "https://commons.wikimedia.org/wiki/Special:FilePath/" +
            "$encoded?width=${widthPx.coerceIn(100, 2000)}"
    }

    fun parseWikipediaSummary(
        json: String,
        lang: String,
        base: ArtistProfile
    ): ArtistProfile {
        val root = jsonOrNull(json) ?: return base
        if (root.str("type") == "disambiguation") return base
        val extract = root.str("extract")
        val description = root.str("description")
        val pageUrl = root.optJSONObject("content_urls")
            ?.optJSONObject("desktop")?.str("page") ?: ""
        val firstSentence = extract.substringBefore(". ")
            .let { if (it.isNotEmpty() && !it.endsWith(".")) "$it." else it }
        val sources = if (pageUrl.isNotEmpty()) {
            base.sources + ArtistSource(
                provider = "Wikipedia ($lang)",
                url = pageUrl,
                license = "CC BY-SA 4.0",
                attribution = "Wikipedia contributors"
            )
        } else base.sources
        return base.copy(
            biography = when {
                extract.isEmpty() -> base.biography
                extract.length >= base.biography.length -> extract
                else -> base.biography
            },
            shortBio = description.ifEmpty {
                base.shortBio.ifEmpty { firstSentence }
            },
            wikidataId = root.str("wikibase_item").ifEmpty { base.wikidataId },
            wikipediaTitle = root.str("title").ifEmpty { base.wikipediaTitle },
            wikipediaLang = lang.ifEmpty { base.wikipediaLang },
            sources = sources
        )
    }

    /** Thumbnail URL from a Wikipedia summary payload, or "". */
    fun wikipediaThumbnailUrl(json: String): String {
        val root = jsonOrNull(json) ?: return ""
        return root.optJSONObject("thumbnail")?.str("source")
            ?.substringBefore('?') ?: ""
    }

    // ------------------------------------------------------------------
    // Merge / status / search
    // ------------------------------------------------------------------

    /**
     * Merge fresh provider data ([incoming]) into [existing].
     * Fields named in existing.userEditedFields always keep the existing
     * value; a manual profile stays manual; a local portrait is never
     * replaced by a not-yet-downloaded commons marker; aliases, sources
     * and gallery files union; discography keeps local ownership marks.
     */
    fun mergeProfiles(existing: ArtistProfile, incoming: ArtistProfile): ArtistProfile {
        val edited = existing.userEditedFields
        fun <T> pick(field: String, old: T, new: T, isEmpty: (T) -> Boolean): T =
            if (field in edited || isEmpty(new)) old else new
        fun pickText(field: String, old: String, new: String): String =
            pick(field, old, new) { it.isBlank() }
        fun pickList(field: String, old: List<String>, new: List<String>): List<String> =
            pick(field, old, new) { it.isEmpty() }

        val aliases = (existing.aliases + incoming.aliases +
            listOf(incoming.displayName))
            .filter {
                it.isNotBlank() &&
                    normalizeName(it) != normalizeName(existing.displayName)
            }
            .distinctBy { normalizeName(it) }
        val sources = (existing.sources + incoming.sources)
            .distinctBy { it.provider.lowercase() + "|" + it.url }
        val gallery = (existing.galleryFiles + incoming.galleryFiles).distinct()
        val portrait = when {
            "portraitFile" in edited -> existing.portraitFile
            existing.portraitFile.isNotEmpty() &&
                !existing.portraitFile.startsWith("commons:") &&
                incoming.portraitFile.startsWith("commons:") ->
                existing.portraitFile
            incoming.portraitFile.isNotEmpty() -> incoming.portraitFile
            else -> existing.portraitFile
        }
        val discography = if ("discography" in edited ||
            incoming.discography.isEmpty()
        ) {
            existing.discography
        } else {
            val owned = existing.discography
                .filter { it.localTrackCount > 0 }
                .associateBy { albumKey(it.title) }
            incoming.discography.map { release ->
                val local = owned[albumKey(release.title)]
                if (local != null && release.localTrackCount == 0) {
                    release.copy(
                        localAlbum = local.localAlbum,
                        localTrackCount = local.localTrackCount
                    )
                } else release
            }
        }
        val merged = existing.copy(
            displayName = pickText("displayName", existing.displayName, incoming.displayName),
            sortName = pickText("sortName", existing.sortName, incoming.sortName),
            aliases = if ("aliases" in edited) existing.aliases else aliases,
            type = pickText("type", existing.type, incoming.type),
            country = pickText("country", existing.country, incoming.country),
            city = pickText("city", existing.city, incoming.city),
            birthDate = pickText("birthDate", existing.birthDate, incoming.birthDate),
            deathDate = pickText("deathDate", existing.deathDate, incoming.deathDate),
            formationDate = pickText(
                "formationDate", existing.formationDate, incoming.formationDate
            ),
            activeYears = pickText(
                "activeYears", existing.activeYears, incoming.activeYears
            ),
            genres = pickList("genres", existing.genres, incoming.genres),
            styles = pickList("styles", existing.styles, incoming.styles),
            instruments = pickList(
                "instruments", existing.instruments, incoming.instruments
            ),
            languages = pickList("languages", existing.languages, incoming.languages),
            labels = pickList("labels", existing.labels, incoming.labels),
            biography = pickText("biography", existing.biography, incoming.biography),
            shortBio = pickText("shortBio", existing.shortBio, incoming.shortBio),
            website = pickText("website", existing.website, incoming.website),
            socialLinks = if ("socialLinks" in edited) existing.socialLinks
                else existing.socialLinks + incoming.socialLinks,
            notes = pickText("notes", existing.notes, incoming.notes),
            musicBrainzId = pickText(
                "musicBrainzId", existing.musicBrainzId, incoming.musicBrainzId
            ),
            wikidataId = pickText(
                "wikidataId", existing.wikidataId, incoming.wikidataId
            ),
            wikipediaTitle = pickText(
                "wikipediaTitle", existing.wikipediaTitle, incoming.wikipediaTitle
            ),
            wikipediaLang = pickText(
                "wikipediaLang", existing.wikipediaLang, incoming.wikipediaLang
            ),
            portraitFile = portrait,
            galleryFiles = if ("galleryFiles" in edited) existing.galleryFiles
                else gallery,
            discography = discography,
            related = pick("related", existing.related, incoming.related) {
                it.isEmpty()
            },
            sources = sources,
            userEditedFields = existing.userEditedFields + incoming.userEditedFields,
            localTrackCount = maxOf(existing.localTrackCount, incoming.localTrackCount),
            localAlbumCount = maxOf(existing.localAlbumCount, incoming.localAlbumCount),
            lastUpdatedAt = maxOf(existing.lastUpdatedAt, incoming.lastUpdatedAt),
            lastCheckedAt = maxOf(existing.lastCheckedAt, incoming.lastCheckedAt),
            version = maxOf(existing.version, incoming.version),
            reviewCandidateJson = incoming.reviewCandidateJson
        )
        val status = when {
            existing.status == "manual" -> "manual"
            merged.reviewCandidateJson.isNotBlank() -> "review"
            else -> statusFor(merged.copy(status = ""))
        }
        return merged.copy(status = status)
    }

    /**
     * Derived completeness status. Explicit manual / review /
     * update-available states are preserved; otherwise the profile is
     * "downloaded" when identity, biography/discography, portrait and
     * genres are substantially present, "partial" when something was
     * fetched, and "not-downloaded" when nothing was.
     */
    fun statusFor(p: ArtistProfile): String {
        if (p.status == "manual") return "manual"
        if (p.reviewCandidateJson.isNotBlank() || p.status == "review") {
            return "review"
        }
        if (p.status == "update-available") return "update-available"
        var parts = 0
        if (p.musicBrainzId.isNotEmpty() || p.wikidataId.isNotEmpty()) parts++
        if (p.biography.isNotEmpty() || p.shortBio.isNotEmpty()) parts++
        if (p.discography.isNotEmpty()) parts++
        if (p.portraitFile.isNotEmpty() &&
            !p.portraitFile.startsWith("commons:")
        ) parts++
        if (p.genres.isNotEmpty()) parts++
        return when {
            parts >= 4 -> "downloaded"
            parts >= 1 -> "partial"
            else -> "not-downloaded"
        }
    }

    /**
     * Search profiles by name, alias, genre or country. Matches the
     * normalized and transliterated forms, so an Ethiopic query finds a
     * Latin-named profile and vice versa. Blank query returns everything,
     * most-played local artists first.
     */
    fun searchProfiles(
        profiles: List<ArtistProfile>,
        query: String
    ): List<ArtistProfile> {
        val q = normalizeName(query)
        val sorted = profiles.sortedWith(
            compareByDescending<ArtistProfile> { it.localTrackCount }
                .thenBy { it.displayName.lowercase() }
        )
        if (q.isEmpty()) return sorted
        val qKey = matchKey(query)
        fun score(p: ArtistProfile): Int {
            val names = listOf(p.displayName) + p.aliases
            var best = 0
            for (name in names) {
                val n = normalizeName(name)
                val k = matchKey(name)
                best = maxOf(
                    best, when {
                        n == q || k == qKey -> 100
                        n.startsWith(q) || k.startsWith(qKey) -> 80
                        n.contains(q) || k.contains(qKey) -> 60
                        nameSimilarity(query, name) >= 0.8 -> 40
                        else -> 0
                    }
                )
            }
            if (best == 0) {
                val meta = (p.genres + p.styles + listOf(p.country, p.city))
                    .joinToString(" ")
                if (normalizeName(meta).contains(q)) best = 20
            }
            return best
        }
        return sorted.map { it to score(it) }
            .filter { it.second > 0 }
            .sortedWith(
                compareByDescending<Pair<ArtistProfile, Int>> { it.second }
                    .thenByDescending { it.first.localTrackCount }
                    .thenBy { it.first.displayName.lowercase() }
            )
            .map { it.first }
    }

    // ------------------------------------------------------------------
    // profile.json serialization (permanent storage format, v1)
    // ------------------------------------------------------------------

    fun profileToJson(p: ArtistProfile): String {
        val obj = JSONObject()
        obj.put("format", "ice-artist-profile")
        obj.put("id", p.id)
        obj.put("displayName", p.displayName)
        obj.put("sortName", p.sortName)
        obj.put("aliases", JSONArray(p.aliases))
        obj.put("type", p.type)
        obj.put("country", p.country)
        obj.put("city", p.city)
        obj.put("birthDate", p.birthDate)
        obj.put("deathDate", p.deathDate)
        obj.put("formationDate", p.formationDate)
        obj.put("activeYears", p.activeYears)
        obj.put("genres", JSONArray(p.genres))
        obj.put("styles", JSONArray(p.styles))
        obj.put("instruments", JSONArray(p.instruments))
        obj.put("languages", JSONArray(p.languages))
        obj.put("labels", JSONArray(p.labels))
        obj.put("biography", p.biography)
        obj.put("shortBio", p.shortBio)
        obj.put("website", p.website)
        obj.put("socialLinks", JSONObject(p.socialLinks))
        obj.put("notes", p.notes)
        obj.put("musicBrainzId", p.musicBrainzId)
        obj.put("wikidataId", p.wikidataId)
        obj.put("wikipediaTitle", p.wikipediaTitle)
        obj.put("wikipediaLang", p.wikipediaLang)
        obj.put("portraitFile", p.portraitFile)
        obj.put("galleryFiles", JSONArray(p.galleryFiles))
        obj.put("discography", JSONArray().apply {
            p.discography.forEach { put(releaseToJson(it)) }
        })
        obj.put("related", JSONArray().apply {
            p.related.forEach { put(relatedToJson(it)) }
        })
        obj.put("sources", JSONArray().apply {
            p.sources.forEach { put(sourceToJson(it)) }
        })
        obj.put("status", p.status)
        obj.put("userEditedFields", JSONArray(p.userEditedFields.toList()))
        obj.put("localTrackCount", p.localTrackCount)
        obj.put("localAlbumCount", p.localAlbumCount)
        obj.put("lastUpdatedAt", p.lastUpdatedAt)
        obj.put("lastCheckedAt", p.lastCheckedAt)
        obj.put("version", p.version)
        obj.put("reviewCandidateJson", p.reviewCandidateJson)
        return obj.toString(2)
    }

    fun releaseToJson(r: ArtistRelease): JSONObject = JSONObject()
        .put("title", r.title).put("type", r.type).put("year", r.year)
        .put("mbid", r.mbid).put("localAlbum", r.localAlbum)
        .put("localTrackCount", r.localTrackCount)

    fun relatedToJson(r: RelatedArtist): JSONObject = JSONObject()
        .put("name", r.name).put("relation", r.relation)
        .put("artistId", r.artistId)

    fun sourceToJson(s: ArtistSource): JSONObject = JSONObject()
        .put("provider", s.provider).put("url", s.url)
        .put("license", s.license).put("attribution", s.attribution)
        .put("retrievedAt", s.retrievedAt)

    fun profileFromJson(s: String): ArtistProfile? {
        val obj = try {
            JSONObject(s)
        } catch (_: Exception) {
            return null
        }
        val id = obj.str("id")
        val name = obj.str("displayName")
        if (id.isEmpty() || name.isEmpty()) return null
        fun strings(key: String): List<String> {
            val arr = obj.optJSONArray(key) ?: return emptyList()
            return (0 until arr.length()).map { arr.optString(it) }
                .filter { it.isNotEmpty() }
        }
        val social = LinkedHashMap<String, String>()
        obj.optJSONObject("socialLinks")?.let { links ->
            for (key in links.keys()) {
                links.optString(key).takeIf { it.isNotEmpty() }
                    ?.let { social[key] = it }
            }
        }
        return ArtistProfile(
            id = id,
            displayName = name,
            sortName = obj.str("sortName"),
            aliases = strings("aliases"),
            type = obj.str("type"),
            country = obj.str("country"),
            city = obj.str("city"),
            birthDate = obj.str("birthDate"),
            deathDate = obj.str("deathDate"),
            formationDate = obj.str("formationDate"),
            activeYears = obj.str("activeYears"),
            genres = strings("genres"),
            styles = strings("styles"),
            instruments = strings("instruments"),
            languages = strings("languages"),
            labels = strings("labels"),
            biography = obj.str("biography"),
            shortBio = obj.str("shortBio"),
            website = obj.str("website"),
            socialLinks = social,
            notes = obj.str("notes"),
            musicBrainzId = obj.str("musicBrainzId"),
            wikidataId = obj.str("wikidataId"),
            wikipediaTitle = obj.str("wikipediaTitle"),
            wikipediaLang = obj.str("wikipediaLang"),
            portraitFile = obj.str("portraitFile"),
            galleryFiles = strings("galleryFiles"),
            discography = obj.optJSONArray("discography").objects()
                .mapNotNull { release ->
                    val title = release.str("title")
                    if (title.isEmpty()) null else ArtistRelease(
                        title = title,
                        type = release.str("type"),
                        year = release.optInt("year", 0),
                        mbid = release.str("mbid"),
                        localAlbum = release.str("localAlbum"),
                        localTrackCount = release.optInt("localTrackCount", 0)
                    )
                },
            related = obj.optJSONArray("related").objects()
                .mapNotNull { rel ->
                    val relName = rel.str("name")
                    if (relName.isEmpty()) null else RelatedArtist(
                        relName, rel.str("relation"), rel.str("artistId")
                    )
                },
            sources = obj.optJSONArray("sources").objects()
                .mapNotNull { source ->
                    val provider = source.str("provider")
                    if (provider.isEmpty()) null else ArtistSource(
                        provider = provider,
                        url = source.str("url"),
                        license = source.str("license"),
                        attribution = source.str("attribution"),
                        retrievedAt = source.optLong("retrievedAt", 0)
                    )
                },
            status = obj.str("status").ifEmpty { "not-downloaded" },
            userEditedFields = strings("userEditedFields").toSet(),
            localTrackCount = obj.optInt("localTrackCount", 0),
            localAlbumCount = obj.optInt("localAlbumCount", 0),
            lastUpdatedAt = obj.optLong("lastUpdatedAt", 0),
            lastCheckedAt = obj.optLong("lastCheckedAt", 0),
            version = obj.optInt("version", 1),
            reviewCandidateJson = obj.str("reviewCandidateJson")
        )
    }

    /** Review-candidate payload stored in ArtistProfile.reviewCandidateJson. */
    fun candidateToJson(candidate: MbCandidate, confidence: Double): String =
        JSONObject()
            .put("id", candidate.id)
            .put("name", candidate.name)
            .put("score", candidate.score)
            .put("type", candidate.type)
            .put("country", candidate.country)
            .put("aliases", JSONArray(candidate.aliases))
            .put("disambiguation", candidate.disambiguation)
            .put("beginYear", candidate.beginYear)
            .put("confidence", confidence)
            .toString()

    fun candidateFromJson(json: String): MbCandidate? {
        val obj = try {
            JSONObject(json)
        } catch (_: Exception) {
            return null
        }
        val id = obj.str("id")
        val name = obj.str("name")
        if (id.isEmpty() || name.isEmpty()) return null
        val aliases = obj.optJSONArray("aliases")?.let { arr ->
            (0 until arr.length()).map { arr.optString(it) }
                .filter { it.isNotEmpty() }
        } ?: emptyList()
        return MbCandidate(
            id = id, name = name, score = obj.optInt("score", 0),
            type = obj.str("type"), country = obj.str("country"),
            aliases = aliases, disambiguation = obj.str("disambiguation"),
            beginYear = obj.optInt("beginYear", 0)
        )
    }
}

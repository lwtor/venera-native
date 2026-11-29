package dev.veneranative.data.comic

import dev.veneranative.core.model.Chapter
import java.text.Normalizer
import java.util.Locale

/** How confidently a source's search result answers the user's title. */
enum class ComicTitleMatch { Strong, Possible, Unrelated }

/**
 * Compares translated comic titles without any external dictionary.
 *
 * This is deliberately a heuristic: it connects spelling variants (`海賊王`/`海贼王`), punctuation
 * differences, and near titles, but cannot connect zero-overlap translations such as
 * `篮球少年王`/`鸭子的天空`. Those need the author anchor or a user-provided alias.
 */
object TitleRelevance {
    const val STRONG_THRESHOLD = 0.82
    const val POSSIBLE_THRESHOLD = 0.50

    /** Zero-overlap results at or below this score are treated as unrelated for the keyword check. */
    const val NOISE_THRESHOLD = 0.30

    /**
     * NFKC folds full-width forms, the map folds common traditional characters, and everything
     * except letters and digits is dropped so `ONE PIECE` / `one-piece` compare equal while CJK
     * titles keep their characters.
     */
    fun normalizeTitle(value: String): String {
        val folded = Normalizer.normalize(value, Normalizer.Form.NFKC)
        val result = StringBuilder(folded.length)
        for (character in folded.lowercase(Locale.ROOT)) {
            val mapped = TRADITIONAL_TO_SIMPLIFIED[character] ?: character
            if (mapped.isLetterOrDigit()) result.append(mapped)
        }
        return result.toString()
    }

    /** 1.0 for the same normalized title; containment and fuzzy similarity below that. */
    fun score(query: String, title: String): Double {
        val left = normalizeTitle(query)
        val right = normalizeTitle(title)
        if (left.isEmpty() || right.isEmpty()) return 0.0
        if (left == right) return 1.0
        val shorter = minOf(left.length, right.length)
        val longer = maxOf(left.length, right.length)
        // A single shared character is not evidence for a one-character query.
        if (shorter < 2) return 0.0
        if (left.contains(right) || right.contains(left)) {
            return (0.94 - 0.015 * (longer - shorter)).coerceIn(0.78, 0.94)
        }
        val edit = 1.0 - levenshtein(left, right).toDouble() / longer
        val sequence = longestCommonSubsequence(left, right).toDouble() / longer
        val bigrams = bigramDice(left, right)
        return maxOf(edit * 0.85, sequence * 0.90, bigrams * 0.85).coerceIn(0.0, 1.0)
    }

    fun classify(score: Double): ComicTitleMatch = when {
        score >= STRONG_THRESHOLD -> ComicTitleMatch.Strong
        score >= POSSIBLE_THRESHOLD -> ComicTitleMatch.Possible
        else -> ComicTitleMatch.Unrelated
    }

    /** Best score across the primary title and all entered aliases. */
    fun bestScore(query: String, aliases: List<String>, title: String): Double =
        (listOf(query) + aliases).maxOfOrNull { score(it, title) } ?: 0.0

    private fun levenshtein(left: String, right: String): Int {
        if (left == right) return 0
        if (left.isEmpty()) return right.length
        if (right.isEmpty()) return left.length
        var previous = IntArray(right.length + 1) { it }
        var current = IntArray(right.length + 1)
        for (i in 1..left.length) {
            current[0] = i
            for (j in 1..right.length) {
                val substitution = previous[j - 1] + if (left[i - 1] == right[j - 1]) 0 else 1
                current[j] = minOf(current[j - 1] + 1, previous[j] + 1, substitution)
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[right.length]
    }

    private fun longestCommonSubsequence(left: String, right: String): Int {
        if (left.isEmpty() || right.isEmpty()) return 0
        var previous = IntArray(right.length + 1)
        var current = IntArray(right.length + 1)
        for (i in 1..left.length) {
            for (j in 1..right.length) {
                current[j] = if (left[i - 1] == right[j - 1]) {
                    previous[j - 1] + 1
                } else {
                    maxOf(previous[j], current[j - 1])
                }
            }
            val swap = previous
            previous = current
            current = swap
            current.fill(0)
        }
        return previous[right.length]
    }

    private fun bigramDice(left: String, right: String): Double {
        if (left.length < 2 || right.length < 2) return 0.0
        val leftCounts = bigramCounts(left)
        val rightCounts = bigramCounts(right)
        var intersection = 0
        leftCounts.forEach { (gram, count) -> intersection += minOf(count, rightCounts[gram] ?: 0) }
        val total = leftCounts.values.sum() + rightCounts.values.sum()
        return if (total == 0) 0.0 else 2.0 * intersection / total
    }

    private fun bigramCounts(value: String): Map<String, Int> = buildMap {
        for (index in 0 until value.length - 1) {
            val gram = value.substring(index, index + 2)
            put(gram, (get(gram) ?: 0) + 1)
        }
    }

    // Titles are mostly simplified Chinese in mainland sources and traditional in a few others;
    // this covers the characters that actually differ in common manga titles. Unknown characters
    // fall through unchanged, and fuzzy scoring still handles the rest.
    private val TRADITIONAL_TO_SIMPLIFIED: Map<Char, Char> = mapOf(
        '賊' to '贼', '龍' to '龙', '劍' to '剑', '戰' to '战', '時' to '时', '馬' to '马',
        '術' to '术', '傳' to '传', '國' to '国', '學' to '学', '園' to '园', '館' to '馆',
        '漢' to '汉', '畫' to '画', '聲' to '声', '優' to '优', '鬥' to '斗', '羅' to '罗',
        '聖' to '圣', '萬' to '万', '與' to '与', '為' to '为', '這' to '这', '個' to '个',
        '們' to '们', '來' to '来', '說' to '说', '對' to '对', '開' to '开', '關' to '关',
        '無' to '无', '雙' to '双', '貓' to '猫', '鳥' to '鸟', '魚' to '鱼', '車' to '车',
        '進' to '进', '東' to '东', '風' to '风', '雲' to '云', '電' to '电', '飛' to '飞',
        '機' to '机', '獸' to '兽', '惡' to '恶', '靈' to '灵', '異' to '异', '變' to '变',
        '體' to '体', '強' to '强', '點' to '点', '擊' to '击', '殺' to '杀', '爭' to '争',
        '權' to '权', '軍' to '军', '隊' to '队', '團' to '团', '會' to '会', '員' to '员',
        '動' to '动',
        '運' to '运', '遊' to '游', '戲' to '戏', '劇' to '剧', '場' to '场', '臺' to '台',
        '灣' to '湾', '門' to '门', '間' to '间', '陽' to '阳', '陰' to '阴', '書' to '书',
        '筆' to '笔', '紙' to '纸', '張' to '张', '紅' to '红', '綠' to '绿', '藍' to '蓝',
        '黃' to '黄', '銀' to '银', '銅' to '铜', '鐵' to '铁', '鋼' to '钢', '彈' to '弹',
        '槍' to '枪', '砲' to '炮', '師' to '师', '醫' to '医', '藥' to '药', '護' to '护',
        '衛' to '卫', '寶' to '宝', '貝' to '贝', '貿' to '贸', '賣' to '卖', '買' to '买',
        '錢' to '钱', '價' to '价', '貴' to '贵', '賤' to '贱', '貧' to '贫', '窮' to '穷',
        '愛' to '爱', '戀' to '恋', '親' to '亲', '媽' to '妈', '兒' to '儿', '孫' to '孙',
        '爺' to '爷', '長' to '长', '輩' to '辈', '歲' to '岁', '齡' to '龄', '夢' to '梦',
        '實' to '实', '現' to '现', '覺' to '觉', '曆' to '历', '歷' to '历', '經' to '经',
        '驗' to '验', '試' to '试', '練' to '练', '習' to '习', '題' to '题', '問' to '问',
        '讀' to '读', '寫' to '写', '聽' to '听', '見' to '见', '聞' to '闻', '語' to '语',
        '話' to '话', '詞' to '词', '詩' to '诗', '樂' to '乐', '藝' to '艺',
    )
}

/** Splits the user's alias field; the primary title is removed and duplicates are folded. */
fun parseComicAliases(input: String, primary: String): List<String> {
    val primaryKey = TitleRelevance.normalizeTitle(primary)
    val seen = HashSet<String>()
    return input.split('/', '／', '、', ',', '，', ';', '；', '\n', '|', '｜')
        .map(String::trim)
        .filter(String::isNotEmpty)
        .filter { TitleRelevance.normalizeTitle(it).let { key -> key.isNotEmpty() && key != primaryKey } }
        .filter { TitleRelevance.normalizeTitle(it).let(seen::add) }
        .take(MAX_COMIC_ALIASES)
}

const val MAX_COMIC_ALIASES = 6

/** A stable key for remembering aliases locally. */
fun aliasMemoryKey(primary: String): String? =
    TitleRelevance.normalizeTitle(primary).takeIf(String::isNotEmpty)

data class ChapterSummary(val count: Int, val latestTitle: String?)

/**
 * Counts every chapter and picks the highest number visible in a chapter title.
 *
 * Source ordering is not trustworthy enough to call the first or last entry "latest": some list
 * newest-first, some oldest-first. A numeric title such as `第1100话` is a directional fact; when
 * no title carries a number the latest title stays unknown instead of guessing.
 */
fun chapterSummary(chapters: List<Chapter>): ChapterSummary {
    val latest = chapters
        .mapNotNull { chapter -> chapterNumber(chapter.title)?.let { number -> number to chapter } }
        .maxByOrNull { it.first }
        ?.second
    return ChapterSummary(count = chapters.size, latestTitle = latest?.title)
}

private val CHAPTER_NUMBER = Regex("\\d+(?:\\.\\d+)?")

private fun chapterNumber(title: String): Double? =
    CHAPTER_NUMBER.findAll(title).lastOrNull()?.value?.toDoubleOrNull()

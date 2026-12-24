package com.intuition.szscooter

import android.content.Context
import android.icu.text.BreakIterator
import android.icu.text.Transliterator
import java.util.Locale

/** A name as it is written on the signs there, and in English where that differs. */
data class Name(val local: String, val english: String?)

/** Chinese names for riders who read English: "石厦村 (Shixia Village)". */
class Names(context: Context) {
    /** Those who read Chinese need no second name. */
    val chinese = context.resources.configuration.locales[0].language == "zh"

    fun both(name: Name): String = if (chinese || name.english == null || name.english == name.local) name.local else "${name.local} (${name.english})"

    /** With English made up for a Chinese name that comes without. */
    fun both(local: String): String = both(Name(local, if (chinese) null else spell(local)))

    companion object {
        private val HAN = Regex("\\p{IsHan}")
        private val KANA = Regex("[\\p{IsHiragana}\\p{IsKatakana}]")
        private val latin by lazy { Transliterator.getInstance("Han-Latin; Latin-ASCII") }

        /** The words that tell what a thing is get translated; the name itself is written the way it sounds. */
        private val WORDS = mapOf(
            "大道" to "Avenue", "路" to "Road", "街" to "Street", "大街" to "Street", "巷" to "Alley", "高速" to "Expressway", "高速公路" to "Expressway",
            "公路" to "Highway", "立交" to "Interchange", "立交桥" to "Interchange", "大桥" to "Bridge", "桥" to "Bridge", "隧道" to "Tunnel",
            "东路" to "East Road", "西路" to "West Road", "南路" to "South Road", "北路" to "North Road", "中路" to "Middle Road",
            "市" to "City", "区" to "District", "县" to "County", "镇" to "Town", "村" to "Village", "新村" to "New Village", "社区" to "Community",
            "街道" to "Subdistrict", "工业区" to "Industrial Park", "工业园" to "Industrial Park", "科技园" to "Science Park", "花园" to "Garden",
            "公园" to "Park", "广场" to "Plaza", "大厦" to "Building", "中心" to "Center", "医院" to "Hospital", "人民医院" to "People's Hospital",
            "学校" to "School", "小学" to "Primary School", "中学" to "Middle School", "大学" to "University", "学院" to "College", "幼儿园" to "Kindergarten",
            "图书馆" to "Library", "博物馆" to "Museum", "体育馆" to "Stadium", "体育中心" to "Sports Center", "酒店" to "Hotel", "银行" to "Bank",
            "商场" to "Mall", "市场" to "Market", "超市" to "Supermarket", "站" to "Station", "地铁站" to "Metro Station", "火车站" to "Railway Station",
            "机场" to "Airport", "码头" to "Pier", "口岸" to "Port", "水库" to "Reservoir", "湖" to "Lake", "河" to "River", "山" to "Mountain",
            "岛" to "Island", "停车场" to "Car Park", "派出所" to "Police Station", "健康服务中心" to "Health Center", "服务中心" to "Service Center",
        )
        /** Signs with two readings, by one that always sounds the way place names say them: Shixia, Changsha, Chongqing. */
        private val SOUNDS = mapOf("厦" to "夏", "长" to "常", "重庆" to "崇庆", "朝阳" to "潮阳")
        private val MIDDLE = setOf("市", "区", "县", "镇", "村")
        private val LONGEST = WORDS.keys.maxOf { it.length }

        /** null when there is nothing Chinese to spell. */
        fun spell(name: String): String? {
            if (!HAN.containsMatchIn(name) || KANA.containsMatchIn(name)) return null
            val out = ArrayList<String>()
            // The kind of thing stands at the end, sometimes more than one: 龙井 | 村 | 幼儿园.
            var rest = name.trim()
            while (true) {
                val end = (minOf(LONGEST, rest.length - 1) downTo 1).firstOrNull { rest.takeLast(it) in WORDS } ?: break
                // One sign is left over: 南山 is a name, not a mountain in the south.
                if (rest.length - end < 2 && out.isEmpty() && end == 1) break
                out.add(0, WORDS.getValue(rest.takeLast(end)))
                rest = rest.dropLast(end)
            }
            val words = BreakIterator.getWordInstance(Locale.CHINESE).apply { setText(rest) }
            val before = ArrayList<String>()
            var single = false // Single signs in a row are one name: 皇 | 岗 is Huanggang.
            var from = words.first()
            while (true) {
                val to = words.next()
                if (to == BreakIterator.DONE) break
                val word = rest.substring(from, to)
                from = to
                if (word.isBlank()) continue
                val known = WORDS[word].takeIf { word.length > 1 || word in MIDDLE && before.isNotEmpty() }
                if (known != null || !HAN.containsMatchIn(word)) { before += known ?: word; single = false; continue }
                val sound = latin.transliterate(SOUNDS.entries.fold(word) { w, (sign, same) -> w.replace(sign, same) }).replace(" ", "")
                if (single && word.length == 1) before[before.lastIndex] += sound else before += sound.replaceFirstChar(Char::uppercase)
                single = word.length == 1
            }
            // A short name is one word, however it was cut: 龙 | 井 is Longjing.
            val joined = if (rest.length <= 3 && rest.all { HAN.matches(it.toString()) }) listOf(before.joinToString("").lowercase().replaceFirstChar(Char::uppercase)) else before
            return (joined + out).filter(String::isNotEmpty).joinToString(" ").replace(Regex(" ([)）,，.、])"), "$1").replace(Regex("([(（]) "), "$1")
        }
    }
}

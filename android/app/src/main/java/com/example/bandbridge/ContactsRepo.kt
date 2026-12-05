package com.example.bandbridge

import android.content.Context
import android.provider.ContactsContract

/**
 * 通讯录读取与搜索。
 *
 * 只读「有号码」的条目，按显示名排序；同一个人的多个号码拆成独立条目
 * （手环上不显示备注，靠昵称后缀区分，例如「付朝兵·工作」）。
 * 搜索同时匹配：中文名、号码片段、拼音全拼、拼音首字母。
 */
object ContactsRepo {

    data class Person(val name: String, val number: String, val type: String = "")

    private val transliterator by lazy {
        try {
            android.icu.text.Transliterator.getInstance("Han-Latin; Latin-ASCII; Lower")
        } catch (e: Throwable) {
            null
        }
    }

    private val pinyinCache = HashMap<String, Pair<String, String>>()

    fun digits(raw: String): String = raw.filter { it.isDigit() }

    fun query(ctx: Context, limit: Int = 400): List<Person> {
        val out = ArrayList<Person>()
        val seen = HashSet<String>()
        try {
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.TYPE
            )
            ctx.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
            )?.use { c ->
                while (c.moveToNext() && out.size < limit) {
                    val name = (if (c.isNull(0)) "" else c.getString(0)).trim()
                    val number = (if (c.isNull(1)) "" else c.getString(1)).trim()
                    if (number.isEmpty()) continue
                    val key = digits(number) + "|" + name
                    if (!seen.add(key)) continue
                    val type = try {
                        val t = if (c.isNull(2)) 0 else c.getInt(2)
                        ContactsContract.CommonDataKinds.Phone.getTypeLabel(
                            ctx.resources, t, ""
                        ).toString()
                    } catch (e: Throwable) {
                        ""
                    }
                    out.add(Person(name.ifEmpty { number }, number, type))
                }
            }
        } catch (e: Throwable) {
            AppLog.w("BandBridge", "query contacts failed", e)
        }
        return out
    }

    private fun pinyin(name: String): Pair<String, String> = pinyinCache.getOrPut(name) {
        val t = transliterator
        if (t == null) {
            Pair("", "")
        } else {
            try {
                val syllables = t.transliterate(name)
                    .split(Regex("[^A-Za-z]+"))
                    .filter { it.isNotEmpty() }
                Pair(
                    syllables.joinToString(""),
                    syllables.mapNotNull { it.firstOrNull()?.toString() }.joinToString("")
                )
            } catch (e: Throwable) {
                Pair("", "")
            }
        }
    }

    fun matches(person: Person, q: String): Boolean {
        if (q.isEmpty()) return true
        val lower = q.lowercase().replace(" ", "")
        if (person.name.contains(q, true)) return true
        if (digits(person.number).contains(digits(q)) && digits(q).isNotEmpty()) return true
        if (Regex("[A-Za-z]").containsMatchIn(q)) {
            val (full, initials) = pinyin(person.name)
            return full.startsWith(lower) || full.contains(lower) || initials.startsWith(lower)
        }
        return false
    }

    fun search(list: List<Person>, q: String): List<Person> =
        if (q.isBlank()) list else list.filter { matches(it, q.trim()) }
}

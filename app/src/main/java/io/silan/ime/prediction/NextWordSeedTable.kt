package io.silan.ime.prediction

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

/**
 * Read-only next-word seed table loaded from `assets/rime/silan_predict_seed.tsv`
 * (CC-BY-4.0, derived from pinned `amzxyz/rime-wanxiang-data`).
 */
class NextWordSeedTable private constructor(
    private val entries: Map<String, List<String>>,
) {
    val prefixCount: Int get() = entries.size

    fun lookup(prevWord: String): List<String> = entries[prevWord].orEmpty()

    override fun toString(): String = "NextWordSeedTable(prefixes=$prefixCount)"

    companion object {
        val EMPTY = NextWordSeedTable(emptyMap())

        fun parse(input: InputStream): NextWordSeedTable =
            parse(BufferedReader(InputStreamReader(input, StandardCharsets.UTF_8)))

        fun parse(reader: BufferedReader): NextWordSeedTable {
            val map = HashMap<String, List<String>>(4096)
            reader.useLines { lines ->
                for (raw in lines) {
                    val line = raw.trim()
                    if (line.isEmpty() || line.startsWith("#")) continue
                    val tab = line.indexOf('\t')
                    if (tab <= 0 || tab >= line.lastIndex) continue
                    val prefix = line.substring(0, tab)
                    if (!EncryptedNextWordStore.isTrackableWord(prefix)) continue
                    val rawNexts = line.substring(tab + 1).split(',')
                    val valid = ArrayList<String>(rawNexts.size)
                    for (candidate in rawNexts) {
                        val trimmed = candidate.trim()
                        if (EncryptedNextWordStore.isTrackableWord(trimmed) && trimmed !in valid) {
                            valid.add(trimmed)
                        }
                    }
                    if (valid.isNotEmpty()) {
                        map[prefix] = valid
                    }
                }
            }
            return NextWordSeedTable(map)
        }

        fun fromMap(entries: Map<String, List<String>>): NextWordSeedTable {
            val clean = HashMap<String, List<String>>(entries.size)
            for ((prefix, nexts) in entries) {
                if (!EncryptedNextWordStore.isTrackableWord(prefix)) continue
                val valid = nexts.filter { EncryptedNextWordStore.isTrackableWord(it) }.distinct()
                if (valid.isNotEmpty()) {
                    clean[prefix] = valid
                }
            }
            return NextWordSeedTable(clean)
        }
    }
}

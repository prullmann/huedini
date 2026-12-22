package app.lawnchair.smartdock

import android.content.Context
import java.nio.ByteBuffer
import java.text.Normalizer

/** The store category of well-known apps, looked up on the device. Built by scripts/store_categories.py. */
class StoreCategories(data: ByteArray) {
    private val names: List<String>
    private val hashes: ByteBuffer
    private val categories: ByteBuffer
    private val count: Int

    init {
        val headerEnd = data.indexOf('\n'.code.toByte())
        names = String(data, 0, headerEnd).split('|')
        count = ByteBuffer.wrap(data).getInt(headerEnd + 1)
        val start = headerEnd + 5
        hashes = ByteBuffer.wrap(data, start, count * 4).slice()
        categories = ByteBuffer.wrap(data, start + count * 4, count).slice()
    }

    fun of(packageName: String): String? {
        val wanted = fnv1a(packageName)
        var low = 0
        var high = count - 1
        while (low <= high) {
            val middle = (low + high) ushr 1
            val order = Integer.compareUnsigned(hashes.getInt(middle * 4), wanted)
            when {
                order < 0 -> low = middle + 1
                order > 0 -> high = middle - 1
                else -> return names[categories.get(middle).toInt()]
            }
        }
        return null
    }

    private fun fnv1a(text: String): Int = text.toByteArray().fold(0x811C9DC5.toInt()) { hash, byte ->
        (hash xor (byte.toInt() and 0xFF)) * 0x01000193
    }

    companion object {
        fun load(context: Context) = StoreCategories(context.assets.open("smartdock/store_categories").use { it.readBytes() })
    }
}

/** Guesses the kind of an app from its name, for apps the store table doesn't know or files under a vague category. */
class AppWords(lines: Sequence<String>) {
    private class Word(val text: String, val anywhere: Boolean, val kind: AppKind)

    private val words = ArrayList<Word>()
    private val packages = ArrayList<Pair<String, AppKind>>()

    init {
        for (line in lines) {
            if (line.isBlank() || line.startsWith('#')) continue
            val parts = line.trim().split(' ')
            val kind = AppKind.valueOf(parts[0].removePrefix("id:"))
            for (part in parts.drop(1)) {
                if (parts[0].startsWith("id:")) {
                    packages += part to kind
                } else {
                    words += Word(part.removePrefix("~"), part.startsWith('~'), kind)
                }
            }
        }
    }

    /** For apps that are known by their exact package name. */
    fun ofPackage(packageName: String): AppKind? = packages.filter { packageName.startsWith(it.first) }.maxByOrNull { it.first.length }?.second

    fun ofName(title: String, packageName: String): AppKind? = longestMatch(title) ?: longestMatch(packageName.split('.').filter { it !in COMMON }.joinToString(" "))

    private fun longestMatch(name: String): AppKind? {
        val plain = Normalizer.normalize(name, Normalizer.Form.NFD).replace(MARKS, "")
        // "TagInfo" counts as one word and as two.
        val split = plain.replace(CAMEL, "$1 $2")
        val parts = "$split $plain".lowercase().split(NO_WORD).filter { it.isNotEmpty() }
        val joined = plain.lowercase().replace(NO_WORD, "")
        return words.filter { word ->
            when {
                word.anywhere -> word.text in joined

                // Short words are too often the start of something else.
                word.text.length < 4 -> word.text in parts

                else -> parts.any { it.startsWith(word.text) }
            }
        }.maxByOrNull { it.text.length }?.kind
    }

    companion object {
        private val MARKS = Regex("\\p{Mn}+")
        private val CAMEL = Regex("([a-z])([A-Z])")
        private val NO_WORD = Regex("[^\\p{L}\\p{N}]+")
        private val COMMON = setOf(
            "com", "org", "net", "de", "nl", "be", "eu", "fr", "uk", "co", "io", "android", "app", "apps", "mobile", "google",
            "client", "free", "www",
        )

        fun load(context: Context) = context.assets.open("smartdock/words.txt").bufferedReader().useLines { AppWords(it) }
    }
}

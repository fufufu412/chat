package com.example.chat.ui.chat.adapter

internal object ImageLinkExtractor {

    private val markdownImage = Regex("""!\[[^\]]*]\((https?://[^\s)]+)\)""")
    private val plainUrl = Regex("""https?://[^\s<>()\[\]{}\"']+""")
    private val imageExtension = Regex("""\.(?:png|jpe?g|webp|gif)(?:[?#].*)?$""", RegexOption.IGNORE_CASE)
    private val listPrefix = Regex("""^(?:[-*+]\s+|\d+[.)]\s+)""")

    fun extract(text: String): List<String> {
        if (!text.contains("http")) return emptyList()

        val urls = linkedSetOf<String>()
        markdownImage.findAll(text).forEach { match ->
            addIfImage(urls, match.groupValues[1])
        }
        plainUrl.findAll(text).forEach { match ->
            addIfImage(urls, match.value)
        }
        return urls.toList()
    }

    fun removeStandaloneImageLinks(text: String): String {
        if (!text.contains("http")) return text

        return text
            .lineSequence()
            .filterNot { line ->
                val trimmed = line.trim().trimEnd(',', '.', '，', '。')
                val withoutPrefix = trimmed.replaceFirst(listPrefix, "")
                isStandaloneImageMarkdown(withoutPrefix) || isStandaloneImageUrl(withoutPrefix)
            }
            .joinToString("\n")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    private fun addIfImage(urls: MutableSet<String>, rawUrl: String) {
        val url = rawUrl.trim().trimEnd(',', '.', '，', '。')
        if (isImageUrl(url)) {
            urls.add(url)
        }
    }

    private fun isStandaloneImageMarkdown(text: String): Boolean {
        val imageMatch = markdownImage.matchEntire(text) ?: return false
        return isImageUrl(imageMatch.groupValues[1])
    }

    private fun isStandaloneImageUrl(text: String): Boolean {
        return plainUrl.matchEntire(text)?.value?.let(::isImageUrl) == true
    }

    private fun isImageUrl(url: String): Boolean {
        val lower = url.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
        return imageExtension.containsMatchIn(lower)
    }
}

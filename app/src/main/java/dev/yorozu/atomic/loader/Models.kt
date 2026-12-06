package dev.yorozu.atomic.loader

data class MangaItem(val title: String, val url: String, val cover: String?)

data class Chapter(val name: String, val url: String)

data class MangaDetails(
    val item: MangaItem,
    val description: String?,
    val chapters: List<Chapter>
)

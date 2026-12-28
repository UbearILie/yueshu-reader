package com.latiao.reader.data.rss

import android.content.Context
import androidx.room.*
import kotlinx.coroutines.flow.Flow

/** RSS 独立数据库，避免改动 reader.db 的版本与迁移 */
@Entity(tableName = "rss_feeds")
data class RssFeedEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val title: String,
    val url: String,
    val siteUrl: String = "",
    val description: String = "",
    val enabled: Boolean = true,
    val addedAt: Long = System.currentTimeMillis(),
    val lastFetchedAt: Long = 0L,
    val lastError: String = ""
)

@Entity(tableName = "rss_articles", indices = [Index("feedId"), Index(value = ["feedId", "guid"], unique = true)])
data class RssArticleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val feedId: Long,
    val guid: String,
    val title: String,
    val link: String = "",
    val author: String = "",
    val publishedAt: Long = 0L,
    val summary: String = "",
    val contentHtml: String = "",
    val contentText: String = "",
    val translatedText: String = "",
    val translatedAt: Long = 0L,
    val fetchAt: Long = System.currentTimeMillis(),
    val read: Boolean = false,
    val starred: Boolean = false,
    val translateMode: String = "original"
)

/** 翻译段落缓存：key = sha256(source|targetLang|model) */
@Entity(tableName = "translate_cache", indices = [Index("key", unique = true), Index("createdAt")])
data class TranslateCacheEntity(
    @PrimaryKey(autoGenerate = true) val uid: Long = 0L,
    val key: String,
    val source: String = "",
    val targetLang: String = "",
    val model: String = "",
    val translated: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val hits: Int = 0
)

/** category / recommended / collectionIds / color 由 CollectionsStore 注入，Room 实体里没有这些列 */
fun RssFeedEntity.toModel(
    category: String = RssCatalog.UNCATEGORIZED,
    recommended: Boolean = false,
    collectionIds: List<String> = emptyList(),
    color: String = ""
) = RssFeed(id, title, url, siteUrl, description, enabled, addedAt, lastFetchedAt, lastError,
    category, recommended, collectionIds, color)
fun RssFeed.toEntity() = RssFeedEntity(id, title, url, siteUrl, description, enabled, addedAt, lastFetchedAt, lastError)

fun RssArticleEntity.toModel() = RssArticle(
    id, feedId, guid, title, link, author, publishedAt, summary, contentHtml, contentText,
    translatedText, translatedAt, fetchAt, read, starred, translateMode
)
fun RssArticle.toEntity() = RssArticleEntity(
    id, feedId, guid, title, link, author, publishedAt, summary, contentHtml, contentText,
    translatedText, translatedAt, fetchAt, read, starred, translateMode
)

@Dao
interface RssDao {
    // 订阅源
    @Query("SELECT * FROM rss_feeds ORDER BY title") suspend fun feeds(): List<RssFeedEntity>
    @Query("SELECT * FROM rss_feeds ORDER BY title") fun feedsFlow(): Flow<List<RssFeedEntity>>
    @Query("SELECT * FROM rss_feeds WHERE id = :id") suspend fun feed(id: Long): RssFeedEntity?
    @Insert suspend fun insertFeed(feed: RssFeedEntity): Long
    @Update suspend fun updateFeed(feed: RssFeedEntity)
    @Query("DELETE FROM rss_feeds WHERE id = :id") suspend fun deleteFeed(id: Long)
    @Query("DELETE FROM rss_articles WHERE feedId = :feedId") suspend fun deleteArticlesOfFeed(feedId: Long)

    // 文章
    @Query("SELECT * FROM rss_articles WHERE (:feedId = 0 OR feedId = :feedId) ORDER BY publishedAt DESC, fetchAt DESC")
    suspend fun articles(feedId: Long): List<RssArticleEntity>
    @Query("SELECT * FROM rss_articles WHERE (:feedId = 0 OR feedId = :feedId) ORDER BY publishedAt DESC, fetchAt DESC")
    fun articlesFlow(feedId: Long): Flow<List<RssArticleEntity>>
    @Query("SELECT * FROM rss_articles WHERE id = :id") suspend fun article(id: Long): RssArticleEntity?
    @Query("SELECT * FROM rss_articles WHERE id = :id") fun articleFlow(id: Long): Flow<RssArticleEntity?>
    @Query("SELECT * FROM rss_articles WHERE feedId = :feedId AND guid = :guid LIMIT 1")
    suspend fun articleByGuid(feedId: Long, guid: String): RssArticleEntity?
    @Upsert suspend fun upsertArticle(article: RssArticleEntity): Long
    @Query("UPDATE rss_articles SET read = 1 WHERE id = :id") suspend fun markRead(id: Long)
    @Query("UPDATE rss_articles SET translatedText = :text, translatedAt = :at, translateMode = :mode WHERE id = :id")
    suspend fun setTranslation(id: Long, text: String, at: Long, mode: String)
    @Query("UPDATE rss_articles SET translateMode = :mode WHERE id = :id") suspend fun setMode(id: Long, mode: String)
    @Query("UPDATE rss_articles SET starred = :starred WHERE id = :id") suspend fun setStarred(id: Long, starred: Boolean)

    // 翻译缓存
    @Query("SELECT * FROM translate_cache WHERE key = :key LIMIT 1") suspend fun cacheGet(key: String): TranslateCacheEntity?
    @Query("UPDATE translate_cache SET hits = hits + 1 WHERE key = :key") suspend fun cacheHit(key: String)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun cachePut(entry: TranslateCacheEntity)
    @Query("DELETE FROM translate_cache WHERE key = :key") suspend fun cacheDelete(key: String)
    @Query("DELETE FROM translate_cache WHERE key IN (SELECT key FROM translate_cache ORDER BY createdAt ASC LIMIT :count)")
    suspend fun cacheDeleteOldest(count: Int)
    @Query("SELECT COUNT(*) FROM translate_cache") suspend fun cacheCount(): Int
    @Query("DELETE FROM translate_cache") suspend fun cacheClear()
}

@Database(
    entities = [RssFeedEntity::class, RssArticleEntity::class, TranslateCacheEntity::class],
    version = 2,
    exportSchema = false
)
abstract class RssDatabase : RoomDatabase() {
    abstract fun rssDao(): RssDao
    companion object {
        @Volatile private var instance: RssDatabase? = null
        fun get(context: Context): RssDatabase = instance ?: synchronized(this) {
            instance ?: run {
                com.latiao.reader.data.db.DbBackup.resetIfVersionMismatch(context.applicationContext, "rss_reader.db", 2)
                Room.databaseBuilder(context.applicationContext, RssDatabase::class.java, "rss_reader.db")
                    .fallbackToDestructiveMigration().build().also { instance = it }
            }
        }
    }
}

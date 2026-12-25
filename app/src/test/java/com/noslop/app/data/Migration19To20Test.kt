package com.noslop.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * NOSLOP_MESH_TOPICS_V1. Runs on the JVM (Robolectric). Builds a real version-19 database from the
 * exported schema (app/schemas/.../19.json), then opens it through Room with MIGRATION_19_20. Room
 * validates every table against the v20 entities after migrating, so a migration that does not produce
 * exactly the v20 schema fails here; the peers already there keep everything and have no topics.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Migration19To20Test {

    private lateinit var context: Context
    private val dbName = "migration-19-20-test.db"
    private var room: NoSlopDatabase? = null

    @Before
    fun setup() {
        context = RuntimeEnvironment.getApplication()
        context.deleteDatabase(dbName)
    }

    @After
    fun tearDown() {
        room?.close()
        context.deleteDatabase(dbName)
    }

    private fun findProjectRoot(): File {
        var dir: File? = File(".").canonicalFile
        while (dir != null) {
            if (File(dir, "app/schemas/com.noslop.app.data.NoSlopDatabase/19.json").exists()) return dir
            if (File(dir, "schemas/com.noslop.app.data.NoSlopDatabase/19.json").exists()) return File(dir, "..").canonicalFile
            dir = dir.parentFile
        }
        error("Could not locate app/schemas/com.noslop.app.data.NoSlopDatabase/19.json")
    }

    private fun createVersion19(): SQLiteDatabase {
        val schema = JsonParser.parseString(
            File(findProjectRoot(), "app/schemas/com.noslop.app.data.NoSlopDatabase/19.json").readText()
        ).asJsonObject.getAsJsonObject("database")
        val file = context.getDatabasePath(dbName)
        file.parentFile?.mkdirs()
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        for (entity in schema.getAsJsonArray("entities")) {
            val e = entity.asJsonObject
            val table = e.get("tableName").asString
            db.execSQL(e.get("createSql").asString.replace("\${TABLE_NAME}", table))
            e.getAsJsonArray("indices")?.forEach { idx ->
                db.execSQL(idx.asJsonObject.get("createSql").asString.replace("\${TABLE_NAME}", table))
            }
        }
        for (q in schema.getAsJsonArray("setupQueries")) db.execSQL(q.asString)
        db.version = 19
        return db
    }

    @Test
    fun migrate19To20_addsCreatorTopics_keepsPeers() = runBlocking {
        createVersion19().apply {
            insertOrThrow("peers", null, ContentValues().apply {
                put("publicKeyB64", "creator"); put("handle", "jazz"); put("tripcode", "t"); put("onionAddress", "c.onion")
                put("encPublicKeyB64", "e"); put("isTrusted", 0); put("isOnline", 1); put("lastSeenAt", 7L)
                put("isTemporary", 1); put("isDiscoverable", 1); put("isCreator", 1); put("isFollowing", 0)
                put("bio", "late night"); put("fundMeLink", "https://fund.example"); put("relationship", "NONE")
                put("verifiedFingerprint", "fp")
            })
            close()
        }

        room = Room.databaseBuilder(context, NoSlopDatabase::class.java, dbName)
            .addMigrations(NoSlopDatabase.MIGRATION_19_20)
            .allowMainThreadQueries()
            .build()
        val peers = room!!.peerDao()

        val p = peers.getPeerByPublicKey("creator")!!
        assertEquals("jazz", p.handle)
        assertTrue(p.isCreator && p.isDiscoverable && p.isTemporary)
        assertEquals("late night", p.bio)
        assertEquals("fp", p.verifiedFingerprint)
        assertNull("no topics until the next announce", p.creatorTopics)
        assertNull(p.topics)

        val topics = CreatorTopics(category = "Music", genres = listOf("Jazz"), flair = "🎷", tags = listOf("live"))
        peers.insertPeer(p.copy(creatorTopics = MeshTopics.toJson(topics)))
        assertEquals(topics, peers.getPeerByPublicKey("creator")!!.topics)
    }
}

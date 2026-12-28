package dev.nuvora.player

import android.database.sqlite.SQLiteDatabase
import androidx.core.database.sqlite.transaction
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject

internal fun createDiscovery(db: SQLiteDatabase) {
    db.execSQL("""CREATE TABLE catalog(scope TEXT,id TEXT,kind TEXT,series TEXT,season INTEGER,number INTEGER,
        year INTEGER)""")
    db.execSQL("CREATE UNIQUE INDEX catalog_lookup ON catalog(scope,id)")
    db.execSQL("CREATE INDEX series_order ON catalog(scope,series,season,number)")
    db.execSQL("CREATE INDEX kind_order ON catalog(scope,kind)")
    db.execSQL("CREATE INDEX year_order ON catalog(scope,year,kind)")
    db.execSQL("CREATE TABLE words(scope TEXT,term TEXT,target TEXT,PRIMARY KEY(scope,term,target)) WITHOUT ROWID")
    db.execSQL("CREATE INDEX word_target ON words(scope,target)")
    db.execSQL("""CREATE TRIGGER forget_version AFTER DELETE ON versions BEGIN
        DELETE FROM catalog WHERE scope=old.scope AND id=old.id;
        DELETE FROM words WHERE scope=old.scope AND target=old.id;
        END""")
    db.execSQL("""CREATE TRIGGER forget_details AFTER DELETE ON cache BEGIN
        DELETE FROM words WHERE scope=old.scope AND target=old.work;
        END""")
    db.execSQL("CREATE TABLE collections(scope TEXT,id TEXT,data BLOB,PRIMARY KEY(scope,id))")
    db.execSQL("CREATE TABLE picks(scope TEXT,list TEXT,work TEXT,data BLOB,PRIMARY KEY(scope,list,work))")
    db.execSQL("CREATE INDEX saved_work ON picks(scope,work)")
    db.execSQL("CREATE INDEX recent_pick ON picks(scope)")
}

internal const val WATCHLIST = "watchlist"
internal data class CollectionName(val id: String, val name: String)
internal data class Criteria(val text: String = "", val kind: VideoKind? = null,
    val year: Int? = null, val quality: Int = 0, val source: Origin? = null, val newest: Boolean = false)

internal data class Card(val kind: VideoKind, val match: String, val title: String, val year: Int? = null,
                        val season: Int? = null, val number: Int? = null, val description: String = "") {
    val id = when (kind) {
        VideoKind.SHOW -> positionDigest("show", match)
        VideoKind.SEASON -> positionDigest("show", match, season.toString())
        else -> positionDigest((kind == VideoKind.EPISODE).toString(), match)
    }

    fun encode(): String = JSONObject().put("kind",kind.name).put("match",match).put("title",title)
        .put("year",year).put("season",season).put("number",number).toString()
    companion object {
        fun decode(value: String) = with(JSONObject(value)) {
            Card(VideoKind.valueOf(getString("kind")),getString("match"),getString("title"),
                opt("year") as? Int,opt("season") as? Int,opt("number") as? Int)
        }
    }
}

internal fun Version.point() = if (!episode) null else Discovery.point(match, title, extra.opt("series") as? String,
    extra.opt("show") as? String, extra.opt("season") as? Int, extra.opt("number") as? Int)

internal fun Version.card(): Card {
    val point = point()
    return Card(if (episode) VideoKind.EPISODE else VideoKind.MOVIE, match, title,
        extra.opt("year") as? Int ?: Discovery.year(title), point?.season, point?.episode)
}

internal class DiscoverIndex(private val db: SQLiteDatabase, private val scope: String, private val key: SecretKey) {
    private val mac = Mac.getInstance("HmacSHA256").apply {
        init(SecretKeySpec(key.encoded,"HmacSHA256"))
        init(SecretKeySpec(doFinal("nuvora.discovery.words".toByteArray()),"HmacSHA256"))
    }

    // Only opaque per-library tokens enter the inverted index. Queries use whole words.
    private fun token(word: String) = android.util.Base64.encodeToString(mac.doFinal(word.toByteArray()), android.util.Base64.NO_WRAP)
    private fun index(target: String, text: String) {
        db.delete("words","scope=? AND target=?",arrayOf(scope,target))
        val terms = Discovery.words(text).take(256)
        if (terms.isEmpty()) return
        val args = terms.flatMap { listOf(scope,token(it),target) }
        db.execSQL("INSERT INTO words VALUES " + terms.joinToString(",") { "(?,?,?)" }, args.toTypedArray())
    }

    fun details(work: String, value: JSONObject) {
        index(work, listOf("title","genres","cast","crew","date").joinToString(" ") { value.optString(it) })
    }

    fun record(row: Version) {
        val point = row.point()
        val series = point?.let { positionDigest("show", it.match) }
        db.execSQL("INSERT OR REPLACE INTO catalog VALUES(?,?,?,?,?,?,?)", arrayOf<Any?>(scope,row.id,
            if (row.episode) "EPISODE" else "MOVIE",series,point?.season,point?.episode,
            row.extra.opt("year") as? Int ?: Discovery.year(row.title)))
        index(row.id, row.title + " " + row.label + " " + point?.title.orEmpty())
    }

    // Work from a bounded set of saved titles, not a correlated score for every library row.
    private fun recommendations(offset: Int): List<String> {
        val seeds = db.rawQuery("SELECT list,work,data FROM picks WHERE scope=? ORDER BY rowid DESC LIMIT 50",
            arrayOf(scope)).use { rows -> buildList {
            while (rows.moveToNext()) add(Card.decode(read(rows.getBlob(2),"pick:${rows.getString(0)}:${rows.getString(1)}")))
        } }
        if (seeds.isEmpty()) return emptyList()
        val shows = mutableSetOf<String>()
        val years = mutableSetOf<Pair<Int,VideoKind>>()
        for (card in seeds) {
            when (card.kind) {
                VideoKind.SHOW, VideoKind.SEASON -> shows += positionDigest("show",card.match)
                VideoKind.EPISODE -> db.rawQuery("""SELECT d.series FROM versions v JOIN catalog d
                    ON d.scope=v.scope AND d.id=v.id WHERE v.scope=? AND v.work=? AND d.series IS NOT NULL LIMIT 1""",
                    arrayOf(scope,card.id)).use { if (it.moveToFirst()) shows += it.getString(0) }
                else -> Unit
            }
            if (card.year != null) years += card.year to card.kind
        }

        // Match metadata only among the at most 100 cached works. Common words in filenames
        // should not turn into unbounded candidate lists.
        val terms = mutableMapOf<String,MutableSet<String>>()
        db.rawQuery("""SELECT c.work,w.term FROM cache c CROSS JOIN words w INDEXED BY word_target
            WHERE c.scope=? AND w.scope=c.scope AND w.target=c.work""", arrayOf(scope)).use {
            while (it.moveToNext()) terms.getOrPut(it.getString(0)) { mutableSetOf() }.add(it.getString(1))
        }
        val wanted = seeds.flatMap { terms[it.id].orEmpty() }.toSet()
        val candidates = linkedMapOf<String,Pair<String,Int>>()
        fun collect(where: String, order: String, params: List<String>, score: Int, limit: Int) {
            val sql = """SELECT v.work,v.rowid FROM catalog d CROSS JOIN versions v
                WHERE d.scope=? AND $where AND v.scope=d.scope AND v.id=d.id
                AND NOT EXISTS(SELECT 1 FROM picks p WHERE p.scope=v.scope AND p.work=v.work)
                ORDER BY $order LIMIT $limit"""
            db.rawQuery(sql,(listOf(scope)+params).toTypedArray()).use { rows ->
                while (rows.moveToNext()) {
                    val id = rows.getString(0)
                    if ((candidates[id]?.second ?: 0) < score) candidates[id] = rows.getString(1) to score
                }
            }
        }
        for (show in shows) collect("d.series=?","d.season,d.number",listOf(show),1000,60)
        if (wanted.isNotEmpty()) for ((work,words) in terms) {
            val score = words.count { it in wanted }
            if (score == 0) continue
            db.rawQuery("""SELECT v.rowid FROM versions v WHERE v.scope=? AND v.work=?
                AND NOT EXISTS(SELECT 1 FROM picks p WHERE p.scope=v.scope AND p.work=v.work) LIMIT 1""",
                arrayOf(scope,work)).use {
                if (it.moveToFirst() && work !in candidates) candidates[work] = it.getString(0) to (score+1)
            }
        }
        for ((year,kind) in years) {
            if (kind == VideoKind.MOVIE || kind == VideoKind.EPISODE)
                collect("d.year=? AND d.kind=?","d.rowid",listOf(year.toString(),kind.name),1,60)
        }
        return candidates.values.sortedByDescending { it.second }.drop(offset).take(UNIFIED_PAGE+1).map { it.first }
    }

    fun results(criteria: Criteria, offset: Int, parent: Card? = null, recommend: Boolean = false): List<String> {
        if (recommend) return recommendations(offset)
        // The common Movies and Episodes views can stop at the first page. All copies of
        // a work share its kind, so an earlier indexed copy always wins.
        val kind = criteria.kind
        if (parent == null && (kind == VideoKind.MOVIE || kind == VideoKind.EPISODE) && criteria == Criteria(kind=kind)) {
            return db.rawQuery("""SELECT v.rowid FROM catalog d INDEXED BY kind_order CROSS JOIN versions v
                WHERE d.scope=? AND d.kind=? AND v.scope=d.scope AND v.id=d.id
                AND NOT EXISTS(SELECT 1 FROM versions p WHERE p.scope=v.scope AND p.work=v.work AND p.rowid<v.rowid)
                ORDER BY d.rowid LIMIT ${UNIFIED_PAGE+1} OFFSET ?""",arrayOf(scope,kind.name,offset.toString())).use { rows ->
                buildList { while (rows.moveToNext()) add(rows.getString(0)) }
            }
        }
        val args = mutableListOf(scope)
        val clauses = mutableListOf("d.scope=?")
        fun condition(sql: String, arg: Any) { clauses += sql; args += arg.toString() }
        val shows = criteria.kind == VideoKind.SHOW
        val seasons = parent?.kind == VideoKind.SHOW
        val episodes = parent?.kind == VideoKind.SEASON
        if (parent != null) {
            condition("d.series=?", positionDigest("show",parent.match))
            if (episodes) condition("d.season=?", requireNotNull(parent.season))
        }
        if (shows) clauses += "d.series IS NOT NULL"
        else criteria.kind?.let { condition("d.kind=?", it.name) }
        criteria.source?.let { condition("v.source=?", it.name) }
        criteria.year?.let { condition("d.year=?", it) }
        if (criteria.quality > 0) condition("v.quality>=?", criteria.quality)
        val words = Discovery.words(criteria.text)
        require(words.size <= 12 && (criteria.text.isBlank() || words.isNotEmpty()))
        // Include cached credits by work and original names by version.
        for (word in words) {
            val term = token(word)
            clauses += """d.id IN (SELECT target FROM words WHERE scope=? AND term=?
                UNION ALL SELECT x.id FROM words w CROSS JOIN versions x
                WHERE w.scope=? AND w.term=? AND x.scope=w.scope AND x.work=w.target
                UNION ALL SELECT x.id FROM words w CROSS JOIN catalog x INDEXED BY series_order
                WHERE w.scope=? AND w.term=? AND x.scope=w.scope AND x.series=w.target)"""
            args += listOf(scope,term,scope,term,scope,term)
        }
        val group = when { shows -> "d.series"; seasons -> "d.season"; else -> "v.work" }
        val order = when {
            seasons -> "d.season"
            episodes -> "min(d.number), firstRow"
            criteria.newest -> "max(d.year) DESC, firstRow"
            else -> "firstRow"
        }
        // Without statistics, SQLite may choose a full kind scan over a rare word.
        val index = if (words.isNotEmpty()) "INDEXED BY catalog_lookup" else ""
        val sql = """SELECT min(v.rowid) AS firstRow
            FROM catalog d $index CROSS JOIN versions v ON d.scope=v.scope AND d.id=v.id
            WHERE ${clauses.joinToString(" AND ")} GROUP BY $group
            ORDER BY $order LIMIT ${UNIFIED_PAGE+1} OFFSET ?"""
        args += offset.toString()
        return db.rawQuery(sql,args.toTypedArray()).use { rows ->
            buildList { while (rows.moveToNext()) add(rows.getString(0)) }
        }
    }

    private fun seal(text: String, id: String) = Envelope.encrypt(key,text.toByteArray(),id.toByteArray())
    private fun read(bytes: ByteArray, id: String) = String(Envelope.decrypt(key,bytes,id.toByteArray()))

    private val journal=SyncJournal(db,scope,key)
    fun seed() {
        val lists=collections()
        lists.forEach { journal.edit("collection:"+it.id,it.name,true) }
        for(list in lists.map { it.id }+WATCHLIST) {
            var offset=0
            do {
                val page=picks(list,offset)
                for(card in page)journal.edit("pick:$list:"+syncHash(card.id),JSONObject(card.encode()),true)
                offset+=page.size
            }while(page.size>UNIFIED_PAGE)
        }
    }

    fun applySynced(name:String,value:Any?) {
        if(name.startsWith("collection:")) {
            val id=name.substringAfter(":")
            if(value is String)db.execSQL("INSERT OR REPLACE INTO collections VALUES(?,?,?)",
                arrayOf(scope,id,seal(value,"list:$id")))
            else {
                db.delete("picks","scope=? AND list=?",arrayOf(scope,id))
                db.delete("collections","scope=? AND id=?",arrayOf(scope,id))
            }
        }
        if(!name.startsWith("pick:"))return
        val list=name.split(":")[1]
        if(value is JSONObject) {
            val card=Card.decode(value.toString())
            // Snapshots arrive in revision order. A renamed list can follow its saved cards.
            if(syncHash(card.id)!=name.substringAfterLast(":"))return
            db.execSQL("INSERT OR REPLACE INTO picks VALUES(?,?,?,?)",arrayOf(scope,list,card.id,
                seal(card.encode(),"pick:$list:${card.id}")))
        } else {
            val work=db.rawQuery("SELECT work FROM picks WHERE scope=? AND list=?",arrayOf(scope,list)).use {
                while(it.moveToNext())if(syncHash(it.getString(0))==name.substringAfterLast(":"))return@use it.getString(0)
                null
            }
            if(work!=null)db.delete("picks","scope=? AND list=? AND work=?",arrayOf(scope,list,work))
        }
    }
    fun collections() = db.rawQuery("SELECT id,data FROM collections WHERE scope=? ORDER BY rowid",arrayOf(scope)).use {
        buildList { while (it.moveToNext()) {
            val id = it.getString(0)
            add(CollectionName(id, read(it.getBlob(1),"list:$id")))
        } }
    }

    fun name(input: String, existing: String? = null, first: Card? = null): String = db.transaction {
        val label = input.trim()
        require(label.length in 1..60 && label.none { it.isISOControl() })
        val lists = collections()
        require(lists.none { it.id != existing && label.equals(it.name, true) })
        if (existing == null) require(lists.size < 50) else require(lists.any { it.id == existing })
        val id = existing ?: UUID.randomUUID().toString()
        execSQL("INSERT OR REPLACE INTO collections VALUES(?,?,?)",arrayOf(scope,id,seal(label,"list:$id")))
        journal.edit("collection:$id",label)
        if (first != null) set(first,id,true)
        id
    }

    fun deleteList(id: String) = db.transaction {
        require(id != WATCHLIST)
        journal.edit("collection:$id",null)
        delete("picks","scope=? AND list=?",arrayOf(scope,id))
        delete("collections","scope=? AND id=?",arrayOf(scope,id))
    }

    fun membership(card: Card) = db.rawQuery("SELECT list FROM picks WHERE scope=? AND work=?",
        arrayOf(scope,card.id)).use { rows -> buildSet { while (rows.moveToNext()) add(rows.getString(0)) } }

    fun set(card: Card, list: String, enabled: Boolean) = db.transaction {
        require(list == WATCHLIST || collections().any { it.id == list })
        journal.edit("pick:$list:"+syncHash(card.id),if(enabled)JSONObject(card.encode()) else null)
        if (enabled) execSQL("INSERT OR REPLACE INTO picks VALUES(?,?,?,?)",
            arrayOf(scope,list,card.id,seal(card.encode(),"pick:$list:${card.id}")))
        else delete("picks","scope=? AND list=? AND work=?",arrayOf(scope,list,card.id))
    }

    fun picks(list: String, offset: Int, limit: Int = UNIFIED_PAGE) = db.rawQuery("""SELECT work,data FROM picks WHERE scope=? AND list=?
        ORDER BY rowid DESC LIMIT ? OFFSET ?""",arrayOf(scope,list,(limit+1).toString(),offset.toString())).use {
        buildList { while (it.moveToNext()) add(Card.decode(read(it.getBlob(1),"pick:$list:${it.getString(0)}"))) }
    }
}

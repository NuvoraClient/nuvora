package dev.nuvora.player

import android.util.Xml
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.share.DiskShare
import java.io.BufferedInputStream
import java.io.InputStream
import java.net.URI
import java.util.concurrent.TimeUnit
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.xmlpull.v1.XmlPullParser

private fun validPart(part: String) = part.isNotBlank() && part != "." && part != ".." &&
    part.none { it.isISOControl() || it == '/' || it == '\\' }

private fun checkedPath(uri: URI): String {
    require(uri.rawQuery == null && uri.rawFragment == null && uri.rawUserInfo == null &&
        !uri.rawPath.contains("%2f", true) && '\uFFFD' !in uri.path)
    val path = uri.path.removePrefix("/").removeSuffix("/")
    require(!uri.rawPath.contains("//") && (path.isEmpty() || path.split('/').all(::validPart)))
    return path
}

internal fun networkFolder(kind: FolderKind, address: String, username: String, password: String): FolderAccess {
    require(kind != FolderKind.DEVICE && address.length <= 2048)
    val uri = URI(address.trim().replace(" ", "%20"))
    val path = checkedPath(uri)
    val user = username.trim()
    require(uri.host != null && uri.port in -1..65535 && uri.port != 0 &&
        user.none(Char::isISOControl) && password.none(Char::isISOControl))
    val origin = if (kind == FolderKind.DAV) {
        require(':' !in user && (user.isNotEmpty() || password.isEmpty()))
        providerOrigin(uri.toASCIIString())
    } else {
        require(uri.scheme == "smb" && user.isNotEmpty() && password.isNotEmpty() &&
            user.split('\\').let { it.size <= 2 && it.all(::validPart) } &&
            path.isNotEmpty() && ':' !in path)
        "smb://" + uri.host.lowercase() + if (uri.port in listOf(-1, 445)) "" else ":${uri.port}"
    }
    val suffix = if (path.isEmpty()) "/" else "/$path/"
    return FolderAccess(kind, origin + URI(null, null, suffix, null).toASCIIString(), user, password)
}

internal class SmbFolder(access: FolderAccess) : FolderReader {
    private val uri = URI(access.address)
    private val parts = checkedPath(uri).split('/')
    private val base = parts.drop(1)
    private val client = SMBClient(SmbConfig.builder().withSigningRequired(true).withDfsEnabled(false)
        .withTimeout(12, TimeUnit.SECONDS).withSoTimeout(15, TimeUnit.SECONDS).build())
    private val share: DiskShare
    init {
        try {
            val connection = client.connect(uri.host, if (uri.port < 0) 445 else uri.port)
            val domain = access.user.substringBefore('\\', "")
            val session = connection.authenticate(AuthenticationContext(access.user.substringAfter('\\'),
                access.password.toCharArray(), domain))
            share = session.connectShare(parts.first()) as DiskShare
        } catch (e: Exception) {
            client.close()
            throw e
        }
    }

    private fun path(relative: String) = (base + if (relative.isEmpty()) emptyList() else relative.split('/'))
        .joinToString("\\") { require(validPart(it) && ':' !in it); it }

    override fun list(parent: String, emit: (FolderItem) -> Unit) {
        share.openDirectory(path(parent), setOf(AccessMask.FILE_LIST_DIRECTORY, AccessMask.FILE_READ_ATTRIBUTES),
            null, SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null).use { directory ->
            for (record in directory) {
                val name = record.fileName
                if (name == "." || name == "..") continue
                require(validPart(name) && ':' !in name)
                if (record.fileAttributes and FileAttributes.FILE_ATTRIBUTE_REPARSE_POINT.value != 0L) continue
                val child = if (parent.isEmpty()) name else "$parent/$name"
                emit(FolderItem(child, name, record.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L,
                    record.endOfFile))
            }
        }
    }

    override fun open(file: FolderItem, offset: Long): InputStream {
        val handle = share.openFile(path(file.path), setOf(AccessMask.FILE_READ_DATA, AccessMask.FILE_READ_ATTRIBUTES),
            null, SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null)
        check(handle.length == file.size)
        return BufferedInputStream(object : InputStream() {
            private var position = offset
            override fun read(): Int {
                val b = ByteArray(1)
                return if (read(b, 0, 1) == 1) b[0].toInt() and 255 else -1
            }
            override fun read(bytes: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                val count = handle.read(bytes, position, off, minOf(len, 65536))
                if (count > 0) position += count
                return count
            }
            override fun close() = handle.close()
        }, 65536)
    }
    override fun close() = client.close()
}

internal class DavFolder(private val access: FolderAccess, private val http: OkHttpClient = client) : FolderReader {
    companion object {
        private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .connectTimeout(10, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).build()
        private const val PROPS = """<propfind xmlns="DAV:"><prop><resourcetype/><getcontentlength/></prop></propfind>"""
    }

    private fun address(path: String, directory: Boolean): String {
        if (path.isEmpty()) return access.address
        require(path.split('/').all(::validPart))
        return access.address + URI(null, null, "/$path", null).toASCIIString().drop(1) + if (directory) "/" else ""
    }

    private fun request(url: String): Request.Builder {
        val request = Request.Builder().url(url).header("Accept-Encoding", "identity")
        if (access.user.isNotEmpty()) request.header("Authorization",
            Credentials.basic(access.user, access.password, Charsets.UTF_8))
        return request
    }

    override fun list(parent: String, emit: (FolderItem) -> Unit) {
        val url = address(parent, true)
        val request = request(url).method("PROPFIND", PROPS.toRequestBody("application/xml; charset=utf-8".toMediaType()))
            .header("Depth", "1").build()
        http.newCall(request).also { it.timeout().timeout(30, TimeUnit.SECONDS) }.execute().use { response ->
            if (response.code in listOf(401, 403)) throw SecurityException()
            check(response.code == 207)
            val source = response.body.source()
            require(!source.request(8L * 1024 * 1024 + 1))
            parse(url, parent, source.readUtf8(), emit)
        }
    }

    internal fun parse(url: String, parent: String, xml: String, emit: (FolderItem) -> Unit) {
        require("<!DOCTYPE" !in xml)
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        parser.setInput(xml.reader())
        val base = URI(url)
        val prefix = checkedPath(base)
        var multistatus = false
        var self = false
        var href: String? = null
        var directory: Boolean? = null
        var size = -1L
        var status = false
        var type: Boolean? = null
        var length = -1L
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            require(parser.depth <= 24)
            if (parser.namespace != "DAV:") continue
            val tag = parser.name
            when (parser.eventType) {
                XmlPullParser.START_TAG -> when (tag) {
                    "multistatus" -> {
                        require(parser.depth == 1)
                        multistatus = true
                    }
                    "response" -> {
                        require(multistatus && parser.depth == 2)
                        href = null
                        directory = null
                        size = -1
                    }
                    "href" -> if (parser.depth == 3) {
                        require(href == null)
                        href = parser.nextText().trim()
                    }
                    "propstat" -> {
                        require(parser.depth == 3)
                        status = false
                        type = null
                        length = -1
                    }
                    "status" -> {
                        val ok = parser.nextText().trim().split(' ').getOrNull(1) == "200"
                        if (parser.depth == 3) require(ok) else status = ok
                    }
                    "resourcetype" -> type = false
                    "collection" -> type = true
                    "getcontentlength" -> length = parser.nextText().trim().toLongOrNull() ?: -1
                }
                XmlPullParser.END_TAG -> when (tag) {
                    "propstat" -> if (status) {
                        if (type != null) directory = type
                        if (length >= 0) size = length
                    }
                    "response" -> {
                        val link = URI(requireNotNull(href))
                        require(link.isAbsolute || link.rawAuthority == null && link.rawPath.startsWith("/"))
                        if (link.isAbsolute) require(providerOrigin(link.toASCIIString()) == providerOrigin(url))
                        val full = checkedPath(link)
                        val folder = requireNotNull(directory)
                        if (full == prefix) {
                            require(folder && !self)
                            self = true
                        } else {
                            require(full.substringBeforeLast('/', "") == prefix)
                            val name = full.substringAfterLast('/')
                            require(validPart(name))
                            emit(FolderItem(if (parent.isEmpty()) name else "$parent/$name", name, folder, size))
                        }
                    }
                }
            }
        }
        check(self)
    }

    override fun open(file: FolderItem, offset: Long): InputStream {
        val request = request(address(file.path, false))
        if (offset > 0) request.header("Range", "bytes=$offset-")
        val response = http.newCall(request.build()).execute()
        try {
            if (response.code in listOf(401, 403)) throw SecurityException()
            if (offset > 0) check(response.code == 206 &&
                response.header("Content-Range")?.startsWith("bytes $offset-") == true)
            else check(response.code == 200)
            val length = response.body.contentLength()
            check(file.size < 0 || length < 0 || file.size - offset == length)
            return response.body.byteStream()
        } catch (e: Exception) {
            response.close()
            throw e
        }
    }
}

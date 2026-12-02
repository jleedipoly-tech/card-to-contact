package com.lnk.cardscan

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

/**
 * 읽은 명함 목록을 화면(Activity)과 분리해 보관한다.
 * - 화면 회전·카메라 사용 중 앱 재생성에도 유지 (메모리)
 * - 앱이 메모리에서 내려가도 유지 (filesDir/cards.json + 사진 파일)
 * 모든 목록 변경은 메인 스레드에서만 한다.
 */
object CardStore {

    class Entry(
        val id: String,
        val contact: CardContact,
        var photoPath: String?,
        var saved: Boolean = false,
        var savedLabel: String = "",
        var lookup: String? = null,
    ) {
        /** 저장 진행 중 (파일에는 기록하지 않음) */
        var saving = false
    }

    val entries = mutableListOf<Entry>()   // 최신이 앞
    var busyText: String? = null
        private set

    /** 현재 화면이 등록하는 갱신 콜백 */
    var listener: (() -> Unit)? = null

    val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var loaded = false
    private val recognizer by lazy { TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build()) }

    private fun file(ctx: Context) = File(ctx.filesDir, "cards.json")
    private fun photoDir(ctx: Context) = File(ctx.filesDir, "photos").apply { mkdirs() }

    fun notifyChanged() = main.post { listener?.invoke() }

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        runCatching {
            val f = file(ctx)
            if (!f.exists()) return
            val arr = JSONArray(f.readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                entries += Entry(
                    id = o.getString("id"),
                    contact = CardContact.fromJson(o.getJSONObject("contact")),
                    photoPath = o.optString("photo").ifBlank { null },
                    saved = o.optBoolean("saved"),
                    savedLabel = o.optString("savedLabel"),
                    lookup = o.optString("lookup").ifBlank { null },
                )
            }
        }
    }

    fun persist(ctx: Context) {
        val arr = JSONArray()
        entries.forEach { e ->
            arr.put(JSONObject().apply {
                put("id", e.id); put("contact", e.contact.toJson()); put("photo", e.photoPath ?: "")
                put("saved", e.saved); put("savedLabel", e.savedLabel); put("lookup", e.lookup ?: "")
            })
        }
        runCatching {
            val f = file(ctx)
            val tmp = File(f.parentFile, "cards.json.tmp")
            tmp.writeText(arr.toString())
            tmp.renameTo(f)
        }
    }

    fun photoBytes(e: Entry): ByteArray? = e.photoPath?.let { p -> File(p).takeIf { it.exists() }?.readBytes() }

    private fun add(ctx: Context, c: CardContact, photo: ByteArray?) {
        val id = UUID.randomUUID().toString()
        val path = photo?.let { bytes -> File(photoDir(ctx), "$id.jpg").also { it.writeBytes(bytes) }.absolutePath }
        entries.add(0, Entry(id, c, path))
        persist(ctx)
        listener?.invoke()
    }

    fun remove(ctx: Context, e: Entry) {
        e.photoPath?.let { File(it).delete() }
        entries.remove(e)
        persist(ctx)
        listener?.invoke()
    }

    fun removeSaved(ctx: Context) {
        entries.filter { it.saved }.forEach { e -> e.photoPath?.let { File(it).delete() } }
        entries.removeAll { it.saved }
        persist(ctx)
        listener?.invoke()
    }

    fun markSaved(ctx: Context, e: Entry, label: String, lookup: Uri?) {
        e.saved = true
        e.savedLabel = label
        e.lookup = lookup?.toString()
        persist(ctx)
        listener?.invoke()
    }

    private fun setBusy(t: String?) = main.post { busyText = t; listener?.invoke() }
    private fun toast(ctx: Context, t: String) = main.post { Toast.makeText(ctx, t, Toast.LENGTH_LONG).show() }

    /** 사진들을 읽어 목록에 추가 (백그라운드). ctx는 applicationContext */
    fun scan(ctx: Context, uris: List<Uri>, apiKey: String, model: String, withPhoto: Boolean) {
        setBusy("명함 읽는 중…")
        io.execute {
            var found = 0
            var notice: String? = null
            uris.forEachIndexed { idx, uri ->
                setBusy("명함 읽는 중… (${idx + 1}/${uris.size})")
                try {
                    val bmp = ImageUtil.load(ctx, uri, 1600)
                    val photo = if (withPhoto) ImageUtil.jpeg(ImageUtil.scale(bmp, 720), 85) else null
                    var list: List<CardContact> = emptyList()
                    if (apiKey.isNotEmpty()) {
                        try {
                            list = ClaudeReader.read(ImageUtil.jpeg(bmp, 85), apiKey, model)
                        } catch (e: Exception) {
                            notice = "Claude 인식 실패 → 기기 내장 인식으로 대신 읽었습니다. (${e.message})"
                        }
                    }
                    if (list.isEmpty()) {
                        val text = Tasks.await(recognizer.process(InputImage.fromBitmap(bmp, 0)))
                        val lines = text.textBlocks.flatMap { b -> b.lines }
                            .sortedWith(compareBy({ it.boundingBox?.top ?: 0 }, { it.boundingBox?.left ?: 0 }))
                            .map { CardParser.Line(it.text, it.boundingBox?.height() ?: 0) }
                        val c = CardParser.parse(lines)
                        if (!c.isEmpty() || c.company.isNotBlank()) list = listOf(c)
                    }
                    found += list.size
                    main.post { list.forEach { add(ctx, it, photo) } }
                } catch (e: Exception) {
                    notice = "사진을 읽지 못했습니다: ${e.message}"
                }
            }
            setBusy(null)
            notice?.let { toast(ctx, it) }
            if (found == 0) toast(ctx, "명함에서 연락처를 찾지 못했습니다. 밝은 곳에서 정면으로 다시 찍어 주세요.")
        }
    }
}

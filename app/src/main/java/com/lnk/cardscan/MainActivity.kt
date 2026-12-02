package com.lnk.cardscan

import android.Manifest
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.gms.tasks.Tasks
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import java.io.File
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private val io = Executors.newSingleThreadExecutor()
    private val recognizer by lazy { TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build()) }
    private lateinit var prefs: SharedPreferences

    private lateinit var cards: LinearLayout
    private lateinit var txtEmpty: TextView
    private lateinit var txtMode: TextView
    private lateinit var progressRow: View
    private lateinit var txtProgress: TextView
    private lateinit var spinner: Spinner
    private lateinit var chkPhoto: CheckBox
    private lateinit var btnSaveAll: MaterialButton

    private var accounts: List<ContactSaver.Account> = emptyList()
    private var pendingShot: Uri? = null

    /** 화면에 떠 있는 명함 카드 하나 */
    private inner class Item(val contact: CardContact, val photo: ByteArray?, val view: View, val saveBtn: MaterialButton, val status: TextView) {
        var saved = false
    }
    private val items = mutableListOf<Item>()

    // ---- 결과 콜백 ----
    private val takePicture = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = pendingShot
        if (ok && uri != null) process(listOf(uri))
    }
    private val pickImages = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { uris ->
        if (uris.isNotEmpty()) process(uris)
    }
    private var afterPermission: (() -> Unit)? = null
    private val askContacts = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res.values.all { it }) {
            loadAccounts()
            afterPermission?.invoke()
        } else {
            toast("연락처 권한이 있어야 저장할 수 있습니다. 설정 > 애플리케이션 > 명함 저장 > 권한에서 허용해 주세요.")
        }
        afterPermission = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = getSharedPreferences("settings", MODE_PRIVATE)
        pendingShot = savedInstanceState?.getString("shot")?.let(Uri::parse)

        val root = findViewById<View>(R.id.root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }

        cards = findViewById(R.id.cards)
        txtEmpty = findViewById(R.id.txtEmpty)
        txtMode = findViewById(R.id.txtMode)
        progressRow = findViewById(R.id.progressRow)
        txtProgress = findViewById(R.id.txtProgress)
        spinner = findViewById(R.id.spinnerAccount)
        chkPhoto = findViewById(R.id.chkPhoto)
        btnSaveAll = findViewById(R.id.btnSaveAll)

        chkPhoto.isChecked = prefs.getBoolean("photo", true)
        chkPhoto.setOnCheckedChangeListener { _, v -> prefs.edit().putBoolean("photo", v).apply() }

        findViewById<MaterialButton>(R.id.btnCamera).setOnClickListener { openCamera() }
        findViewById<MaterialButton>(R.id.btnGallery).setOnClickListener {
            pickImages.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
        findViewById<MaterialButton>(R.id.btnSettings).setOnClickListener { showSettings() }
        btnSaveAll.setOnClickListener { withContactsPermission { saveAll() } }

        updateMode()
        if (hasContactsPermission()) loadAccounts() else withContactsPermission { }

        handleShareIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShareIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingShot?.let { outState.putString("shot", it.toString()) }
    }

    override fun onDestroy() {
        super.onDestroy()
        io.shutdown()
    }

    @Suppress("DEPRECATION")
    private fun handleShareIntent(intent: Intent?) {
        if (intent == null) return
        val uris: List<Uri> = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(
                if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            )
            Intent.ACTION_SEND_MULTIPLE ->
                (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM))?.toList() ?: emptyList()
            else -> emptyList()
        }
        if (uris.isNotEmpty()) {
            intent.action = null
            process(uris)
        }
    }

    // ---- 촬영 ----
    private fun openCamera() {
        val dir = File(cacheDir, "shots").apply { mkdirs() }
        dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000 }?.forEach { it.delete() }
        val file = File(dir, "card_${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        pendingShot = uri
        try {
            takePicture.launch(uri)
        } catch (e: Exception) {
            toast("카메라 앱을 열 수 없습니다.")
        }
    }

    // ---- 인식 ----
    private fun updateMode() {
        val key = prefs.getString("api_key", "").orEmpty()
        txtMode.text = if (key.isNotBlank())
            "인식 방식: Claude AI (${prefs.getString("model", DEFAULT_MODEL)}) · 실패 시 기기 내장 인식"
        else
            "인식 방식: 기기 내장 (오프라인·무료) · 설정에서 Claude API 키를 넣으면 더 정확해집니다"
    }

    private fun process(uris: List<Uri>) {
        showProgress("명함 읽는 중…")
        val key = prefs.getString("api_key", "").orEmpty().trim()
        val model = prefs.getString("model", DEFAULT_MODEL).orEmpty().ifBlank { DEFAULT_MODEL }
        val withPhoto = chkPhoto.isChecked
        io.execute {
            var found = 0
            var notice: String? = null
            uris.forEachIndexed { idx, uri ->
                runOnUiThread { showProgress("명함 읽는 중… (${idx + 1}/${uris.size})") }
                try {
                    val bmp = ImageUtil.load(this, uri, 1600)
                    val photo = if (withPhoto) ImageUtil.jpeg(ImageUtil.scale(bmp, 720), 85) else null
                    var list: List<CardContact> = emptyList()
                    if (key.isNotEmpty()) {
                        try {
                            list = ClaudeReader.read(ImageUtil.jpeg(bmp, 85), key, model)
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
                    runOnUiThread { list.forEach { addCard(it, photo) } }
                } catch (e: Exception) {
                    notice = "사진을 읽지 못했습니다: ${e.message}"
                }
            }
            runOnUiThread {
                hideProgress()
                notice?.let { toast(it) }
                if (found == 0) toast("명함에서 연락처를 찾지 못했습니다. 밝은 곳에서 정면으로 다시 찍어 주세요.")
            }
        }
    }

    private fun showProgress(t: String) { progressRow.visibility = View.VISIBLE; txtProgress.text = t }
    private fun hideProgress() { progressRow.visibility = View.GONE }

    // ---- 결과 카드 ----
    private data class Field(val label: String, val type: Int, val read: (CardContact) -> String, val write: (CardContact, String) -> Unit, val multi: Boolean = false)

    private val fields = listOf(
        Field("이름", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PERSON_NAME, { it.name }, { c, v -> c.name = v; c.familyName = ""; c.givenName = "" }),
        Field("회사", InputType.TYPE_CLASS_TEXT, { it.company }, { c, v -> c.company = v }),
        Field("부서", InputType.TYPE_CLASS_TEXT, { it.department }, { c, v -> c.department = v }),
        Field("직함", InputType.TYPE_CLASS_TEXT, { it.title }, { c, v -> c.title = v }),
        Field("휴대폰", InputType.TYPE_CLASS_PHONE, { it.mobile }, { c, v -> c.mobile = v }),
        Field("회사 전화", InputType.TYPE_CLASS_PHONE, { it.phone }, { c, v -> c.phone = v }),
        Field("팩스", InputType.TYPE_CLASS_PHONE, { it.fax }, { c, v -> c.fax = v }),
        Field("이메일", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, { it.email }, { c, v -> c.email = v }),
        Field("웹사이트", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI, { it.website }, { c, v -> c.website = v }),
        Field("우편번호", InputType.TYPE_CLASS_NUMBER, { it.postalCode }, { c, v -> c.postalCode = v }),
        Field("주소", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE, { it.address }, { c, v -> c.address = v }, true),
        Field("메모", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE, { it.note }, { c, v -> c.note = v }, true),
    )

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun addCard(c: CardContact, photo: ByteArray?) {
        txtEmpty.visibility = View.GONE
        val card = MaterialCardView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) }
            radius = dp(16).toFloat()
            strokeWidth = dp(1)
        }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(16)) }
        card.addView(box)

        val head = TextView(this).apply { textSize = 20f; setTypeface(typeface, android.graphics.Typeface.BOLD) }
        fun refreshHead() { head.text = listOf(c.name.ifBlank { "(이름 없음)" }, c.title).filter { it.isNotBlank() }.joinToString("  ·  ") }
        refreshHead()
        box.addView(head)

        for (f in fields) {
            val til = TextInputLayout(this).apply {
                hint = f.label
                boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
            }
            val et = TextInputEditText(til.context).apply {
                inputType = f.type
                setText(f.read(c))
                if (!f.multi) maxLines = 1
                doAfterChanged { v -> f.write(c, v); if (f.label == "이름" || f.label == "직함") refreshHead() }
            }
            til.addView(et)
            box.addView(til)
        }

        val status = TextView(this).apply { textSize = 14f; setPadding(0, dp(8), 0, 0); visibility = View.GONE }
        box.addView(status)

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(12), 0, 0) }
        val save = MaterialButton(this).apply {
            text = "연락처에 저장"
            layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f)
        }
        val remove = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "삭제"
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(52)).apply { marginStart = dp(8) }
        }
        row.addView(save); row.addView(remove)
        box.addView(row)

        val item = Item(c, photo, card, save, status)
        save.setOnClickListener { withContactsPermission { saveOne(item, confirmDuplicate = true) } }
        remove.setOnClickListener {
            cards.removeView(card); items.remove(item); refreshSaveAll()
            if (items.isEmpty()) txtEmpty.visibility = View.VISIBLE
        }
        items += item
        cards.addView(card, 0)
        refreshSaveAll()
    }

    private fun TextInputEditText.doAfterChanged(block: (String) -> Unit) {
        addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) { block(s?.toString().orEmpty()) }
        })
    }

    private fun refreshSaveAll() {
        btnSaveAll.visibility = if (items.count { !it.saved } >= 2) View.VISIBLE else View.GONE
    }

    // ---- 저장 ----
    private fun hasContactsPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_CONTACTS) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    private fun withContactsPermission(action: () -> Unit) {
        if (hasContactsPermission()) { action(); return }
        afterPermission = action
        askContacts.launch(arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS))
    }

    private fun loadAccounts() {
        io.execute {
            val list = ContactSaver.accounts(this)
            runOnUiThread {
                accounts = list
                spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, list.map { it.label })
                val savedKey = prefs.getString("account", null)
                val idx = list.indexOfFirst { it.key == savedKey }.takeIf { it >= 0 } ?: 0
                spinner.setSelection(idx)
                spinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) {
                        accounts.getOrNull(pos)?.let { prefs.edit().putString("account", it.key).apply() }
                    }
                    override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
                }
            }
        }
    }

    private fun currentAccount(): ContactSaver.Account =
        accounts.getOrNull(spinner.selectedItemPosition) ?: ContactSaver.Account(null, null, "휴대전화 (기본)")

    private fun saveOne(item: Item, confirmDuplicate: Boolean, onDone: (() -> Unit)? = null) {
        if (item.saved) { onDone?.invoke(); return }
        val c = item.contact
        if (c.name.isBlank() && c.mobile.isBlank() && c.email.isBlank() && c.phone.isBlank()) {
            toast("이름이나 전화번호를 입력해 주세요."); return
        }
        val account = currentAccount()
        val photo = if (chkPhoto.isChecked) item.photo else null
        item.saveBtn.isEnabled = false
        io.execute {
            val dup = if (confirmDuplicate) ContactSaver.findExisting(this, c.mobile) else null
            if (dup != null) {
                runOnUiThread {
                    item.saveBtn.isEnabled = true
                    MaterialAlertDialogBuilder(this)
                        .setTitle("이미 있는 번호")
                        .setMessage("${c.mobile} 번호가 '$dup'(으)로 이미 저장돼 있습니다. 그래도 새 연락처로 저장할까요?")
                        .setNegativeButton("취소", null)
                        .setPositiveButton("저장") { _, _ -> saveOne(item, confirmDuplicate = false, onDone = onDone) }
                        .show()
                }
                return@execute
            }
            val result = runCatching { ContactSaver.save(this, c, account, photo) }
            runOnUiThread {
                result.onSuccess { lookup ->
                    item.saved = true
                    item.saveBtn.text = "연락처 열기"
                    item.saveBtn.isEnabled = lookup != null
                    item.saveBtn.setOnClickListener { lookup?.let { openContact(it) } }
                    item.status.visibility = View.VISIBLE
                    item.status.text = "✓ ${account.label}에 저장됨"
                    refreshSaveAll()
                    if (onDone == null) toast("${c.name.ifBlank { "연락처" }} 저장 완료")
                    onDone?.invoke()
                }.onFailure {
                    item.saveBtn.isEnabled = true
                    toast("저장 실패: ${it.message}")
                }
            }
        }
    }

    private fun saveAll() {
        val pending = items.filter { !it.saved }
        if (pending.isEmpty()) return
        var i = 0
        fun next() {
            if (i >= pending.size) { toast("${pending.size}명 저장 완료"); return }
            saveOne(pending[i++], confirmDuplicate = true) { next() }
        }
        next()
    }

    private fun openContact(uri: Uri) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }.onFailure { toast("연락처 앱을 열 수 없습니다.") }
    }

    // ---- 설정 ----
    private fun showSettings() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(8), dp(24), 0) }
        val info = TextView(this).apply {
            text = "Claude API 키를 넣으면 사진을 Claude가 직접 읽어 이름·직함·주소를 더 정확하게 나눕니다. 비워 두면 기기 안에서만 처리합니다(무료·오프라인). 키는 console.anthropic.com에서 발급하며 사용량만큼 요금이 나옵니다."
            textSize = 14f
        }
        val keyTil = TextInputLayout(this).apply { hint = "Claude API 키 (sk-ant-…)"; endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE }
        val keyEt = TextInputEditText(keyTil.context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.getString("api_key", ""))
        }
        keyTil.addView(keyEt)
        val modelTil = TextInputLayout(this).apply { hint = "모델" }
        val modelEt = TextInputEditText(modelTil.context).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setText(prefs.getString("model", DEFAULT_MODEL))
        }
        modelTil.addView(modelEt)
        box.addView(info); box.addView(keyTil); box.addView(modelTil)
        MaterialAlertDialogBuilder(this)
            .setTitle("인식 설정")
            .setView(box)
            .setNegativeButton("취소", null)
            .setPositiveButton("저장") { _, _ ->
                prefs.edit()
                    .putString("api_key", keyEt.text?.toString()?.trim().orEmpty())
                    .putString("model", modelEt.text?.toString()?.trim().orEmpty().ifBlank { DEFAULT_MODEL })
                    .apply()
                updateMode()
            }
            .show()
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    companion object {
        const val DEFAULT_MODEL = "claude-haiku-5-5"
    }
}

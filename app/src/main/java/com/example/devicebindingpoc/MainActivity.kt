package com.example.devicebindingpoc

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.view.GravityCompat
import androidx.drawerlayout.widget.DrawerLayout
import com.google.android.material.tabs.TabLayout
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

data class AccountTabItem(
    val title: String,
    val url: String
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("title", title)
        put("url", url)
    }

    companion object {
        fun fromJson(obj: JSONObject): AccountTabItem = AccountTabItem(
            title = obj.optString("title", "Tab"),
            url = obj.optString("url", "https://student.metmans.edu.eg/home")
        )
    }
}

data class DeviceProfile(
    val name: String,
    val deviceId: String,
    val deviceKey: String,
    val userAgent: String,
    val numId: String = "",
    val password: String = "",
    val isOwnAccount: Boolean = false,
    val tabs: MutableList<AccountTabItem> = mutableListOf()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("name", name)
        put("device_id", deviceId)
        put("device_key", deviceKey)
        put("user_agent", userAgent)
        put("num_id", numId)
        put("password", password)
        put("is_own_account", isOwnAccount)
        val tabArr = JSONArray()
        tabs.forEach { tabArr.put(it.toJson()) }
        put("tabs", tabArr)
    }

    companion object {
        fun fromJson(obj: JSONObject): DeviceProfile {
            val loadedTabs = mutableListOf<AccountTabItem>()
            val arr = obj.optJSONArray("tabs")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    loadedTabs.add(AccountTabItem.fromJson(arr.getJSONObject(i)))
                }
            }
            if (loadedTabs.isEmpty()) {
                loadedTabs.add(AccountTabItem("الرئيسية", "https://student.metmans.edu.eg/home"))
            }
            return DeviceProfile(
                name = obj.optString("name", "account"),
                deviceId = obj.optString("device_id", obj.optString("id", "")),
                deviceKey = obj.optString("device_key", obj.optString("mdk", obj.optString("key", ""))),
                userAgent = obj.optString(
                    "user_agent",
                    obj.optString(
                        "ua",
                        "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/158.0.0.0 Mobile Safari/537.36"
                    )
                ),
                numId = obj.optString("num_id", ""),
                password = obj.optString("password", ""),
                isOwnAccount = obj.optBoolean("is_own_account", false),
                tabs = loadedTabs
            )
        }
    }
}

class MainActivity : AppCompatActivity() {

    private val loginUrl = "https://student.metmans.edu.eg/login"
    private val homeUrl = "https://student.metmans.edu.eg/home"
    private val localBridgePort = 2424

    private val profiles = mutableListOf<DeviceProfile>()
    private val activityLogs = mutableListOf<String>()

    private lateinit var drawerLayout: DrawerLayout
    private lateinit var spinner: Spinner
    private lateinit var btnToggleActivate: Button
    private lateinit var tvStateBadge: TextView
    private lateinit var tvSubInfo: TextView
    private lateinit var tvDrawerProfileInfo: TextView
    private lateinit var captureBanner: LinearLayout
    private lateinit var tvCaptureTitle: TextView
    private lateinit var tvCaptureStatus: TextView
    private lateinit var accountTabLayout: TabLayout
    private lateinit var progressBar: ProgressBar
    private lateinit var webView: WebView
    private lateinit var adapter: ArrayAdapter<String>

    private lateinit var clipboardManager: ClipboardManager
    private var lastProcessedClipboardText: String = ""
    private var clipboardListenerRegistered: Boolean = false

    private val bridgeRunning = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null

    private var isSessionActive: Boolean = false
    private var activeProfile: DeviceProfile? = null
    private var autoCaptureArmed: Boolean = false
    private var autoSavedThisCycle: Boolean = false
    private var updatingTabsProgrammatically: Boolean = false

    private val profilesStoreFile: File
        get() = File(filesDir, "z24_profiles.json")

    private val importFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let { importProfileFromUri(it) }
    }

    private val clipboardListener = ClipboardManager.OnPrimaryClipChangedListener {
        if (!autoCaptureArmed) return@OnPrimaryClipChangedListener
        val text = readClipboardText()
        if (text.isNotBlank() && text != lastProcessedClipboardText) {
            lastProcessedClipboardText = text
            val parsed = parseSmartProfileText(text)
            if (parsed != null) {
                runOnUiThread {
                    saveAndActivateImportedProfile(
                        parsed,
                        "تم السحب والحفظ والتفعيل تلقائياً من الحافظة (${parsed.name})"
                    )
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        clipboardManager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

        drawerLayout = findViewById(R.id.drawerLayout)
        spinner = findViewById(R.id.profileSpinner)
        btnToggleActivate = findViewById(R.id.btnToggleActivate)
        tvStateBadge = findViewById(R.id.tvStateBadge)
        tvSubInfo = findViewById(R.id.tvSubInfo)
        tvDrawerProfileInfo = findViewById(R.id.tvDrawerProfileInfo)
        captureBanner = findViewById(R.id.captureBanner)
        tvCaptureTitle = findViewById(R.id.tvCaptureTitle)
        tvCaptureStatus = findViewById(R.id.tvCaptureStatus)
        accountTabLayout = findViewById(R.id.accountTabLayout)
        accountTabLayout.tabMode = TabLayout.MODE_SCROLLABLE
        progressBar = findViewById(R.id.progressBar)
        webView = findViewById(R.id.webView)

        val hadSavedProfiles = profilesStoreFile.exists() && loadProfiles() && profiles.isNotEmpty()

        adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            profiles.map { formatProfileLabel(it) }.toMutableList()
        )
        spinner.adapter = adapter

        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val selected = profiles.getOrNull(position)
                tvDrawerProfileInfo.text = "البروفايل المحدد: ${selected?.name ?: "-"}"
                if (isSessionActive && activeProfile != selected) {
                    setInactiveState(clearWebView = false)
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        setupWebView()
        setupButtons()
        setupAccountTabsListener()
        startLocalBridgeServer()
        updateActivationUi()

        if (!hadSavedProfiles) {
            activateAutoCaptureMode(openLoginNow = true, showBrowserHelper = false)
        } else {
            captureBanner.visibility = View.GONE
            tvDrawerProfileInfo.text = "البروفايل المحدد: ${profiles[0].name}"
            addLog("تم تحميل ${profiles.size} بروفايل محفوظ")
        }

        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        registerClipboardWatch()
        if (autoCaptureArmed) {
            val currentClip = readClipboardText()
            if (currentClip.isNotBlank() && currentClip != lastProcessedClipboardText) {
                lastProcessedClipboardText = currentClip
                parseSmartProfileText(currentClip)?.let {
                    saveAndActivateImportedProfile(
                        it,
                        "تم السحب والحفظ والتفعيل تلقائياً (${it.name})"
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        unregisterClipboardWatch()
        stopLocalBridgeServer()
        super.onDestroy()
    }

    private fun registerClipboardWatch() {
        if (!clipboardListenerRegistered) {
            clipboardManager.addPrimaryClipChangedListener(clipboardListener)
            clipboardListenerRegistered = true
        }
    }

    private fun unregisterClipboardWatch() {
        if (clipboardListenerRegistered) {
            clipboardManager.removePrimaryClipChangedListener(clipboardListener)
            clipboardListenerRegistered = false
        }
    }

    private fun readClipboardText(): String {
        return clipboardManager.primaryClip?.getItemAt(0)?.text?.toString()?.trim().orEmpty()
    }

    private fun startLocalBridgeServer() {
        if (bridgeRunning.getAndSet(true)) return
        Thread {
            try {
                val loopAddr = InetAddress.getByName("127.0.0.1")
                val socket = ServerSocket(localBridgePort, 16, loopAddr)
                serverSocket = socket
                addLog("تشغيل مستقبل الالتقاط المحلي على 127.0.0.1:$localBridgePort")

                while (bridgeRunning.get()) {
                    val client = try {
                        socket.accept()
                    } catch (_: Exception) {
                        break
                    }
                    Thread { handleBridgeClient(client) }.start()
                }
            } catch (_: Exception) {
                bridgeRunning.set(false)
            }
        }.start()
    }

    private fun stopLocalBridgeServer() {
        bridgeRunning.set(false)
        try {
            serverSocket?.close()
        } catch (_: Exception) {}
        serverSocket = null
    }

    private fun handleBridgeClient(client: Socket) {
        client.use { sock ->
            val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
            val requestLine = reader.readLine() ?: return
            var contentLength = 0
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                if (line.lowercase(Locale.US).startsWith("content-length:")) {
                    contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                }
            }

            val bodyBuilder = StringBuilder()
            if (contentLength > 0) {
                val buf = CharArray(contentLength)
                var total = 0
                while (total < contentLength) {
                    val read = reader.read(buf, total, contentLength - total)
                    if (read <= 0) break
                    total += read
                }
                bodyBuilder.append(buf, 0, total)
            }

            val rawTarget = requestLine.split(" ").getOrNull(1).orEmpty()
            val queryPart = rawTarget.substringAfter("?", "")
            val decodedQuery = if (queryPart.isNotBlank()) {
                URLDecoder.decode(queryPart, "UTF-8")
            } else ""

            val combinedPayload = listOf(bodyBuilder.toString(), decodedQuery)
                .filter { it.isNotBlank() }
                .joinToString("\n")

            val parsed = parseSmartProfileText(combinedPayload)
            val statusCode = if (parsed != null) "200 OK" else "400 Bad Request"
            val responseBody = if (parsed != null) {
                "{\"status\":\"captured\",\"profile\":\"${parsed.name}\"}"
            } else {
                "{\"status\":\"missing_fields\"}"
            }

            val out = OutputStreamWriter(sock.getOutputStream())
            out.write("HTTP/1.1 $statusCode\r\n")
            out.write("Content-Type: application/json; charset=utf-8\r\n")
            out.write("Access-Control-Allow-Origin: *\r\n")
            out.write("Content-Length: ${responseBody.toByteArray().size}\r\n")
            out.write("Connection: close\r\n\r\n")
            out.write(responseBody)
            out.flush()

            if (parsed != null) {
                runOnUiThread {
                    saveAndActivateImportedProfile(
                        parsed,
                        "تم الالتقاط والحفظ والتفعيل تلقائياً عبر المنفذ المحلي (${parsed.name})"
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(incoming: Intent?) {
        val dataUri = incoming?.data ?: return
        if (dataUri.scheme == "z24" && dataUri.host == "import") {
            val devId = dataUri.getQueryParameter("device_id").orEmpty()
            val mdk = dataUri.getQueryParameter("device_key")
                ?: dataUri.getQueryParameter("mdk").orEmpty()
            val ua = dataUri.getQueryParameter("user_agent")
                ?: webView.settings.userAgentString
            val name = dataUri.getQueryParameter("name")
                ?: "account_${profiles.size + 1}"
            val numId = dataUri.getQueryParameter("num_id").orEmpty()
            val pass = dataUri.getQueryParameter("password").orEmpty()

            if (mdk.isNotBlank() || devId.isNotBlank()) {
                val captured = DeviceProfile(
                    name = name,
                    deviceId = devId,
                    deviceKey = mdk,
                    userAgent = ua,
                    numId = numId,
                    password = pass,
                    isOwnAccount = profiles.isEmpty(),
                    tabs = mutableListOf(AccountTabItem("الرئيسية", homeUrl))
                )
                saveAndActivateImportedProfile(captured, "تم السحب والحفظ والتفعيل تلقائياً ($name)")
            }
            return
        }
        importProfileFromUri(dataUri)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                val currentUrl = url.orEmpty()

                if (isSessionActive && currentUrl.contains("/login")) {
                    activeProfile?.let { injectCredentialsIfPresent(it) }
                }

                if (autoCaptureArmed && !autoSavedThisCycle) {
                    if (currentUrl.contains("/home") || currentUrl.contains("/student/") || currentUrl.contains("/mail")) {
                        autoSavedThisCycle = true
                        captureAndAutoSaveProfile()
                    }
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progressBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
                progressBar.progress = newProgress
            }
        }
    }

    private fun setupButtons() {
        findViewById<Button>(R.id.btnMenu).setOnClickListener {
            drawerLayout.openDrawer(GravityCompat.START)
        }

        btnToggleActivate.setOnClickListener {
            if (isSessionActive) {
                setInactiveState(clearWebView = true)
                Toast.makeText(this, "تم إغلاق الجلسة (مغلق)", Toast.LENGTH_SHORT).show()
            } else {
                val selected = profiles.getOrNull(spinner.selectedItemPosition)
                if (selected == null) {
                    Toast.makeText(this, "لا يوجد بروفايل محدد للتفعيل", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                activateProfileSession(selected)
            }
        }

        findViewById<Button>(R.id.drawerSmartPaste).apply {
            text = "سحب تلقائي من المتصفح / الحافظة"
            setOnClickListener {
                drawerLayout.closeDrawer(GravityCompat.START)
                startBrowserAutoCaptureFlow()
            }
        }

        findViewById<Button>(R.id.drawerNewProfile).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            showProfileEditorDialog(existing = null)
        }

        findViewById<Button>(R.id.drawerEditProfile).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            val current = profiles.getOrNull(spinner.selectedItemPosition)
            if (current == null) {
                Toast.makeText(this, "لا يوجد بروفايل محدد للتعديل", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            showProfileEditorDialog(existing = current)
        }

        findViewById<Button>(R.id.drawerDeleteProfile).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            val idx = spinner.selectedItemPosition
            val current = profiles.getOrNull(idx)
            if (current == null) {
                Toast.makeText(this, "لا يوجد بروفايل محدد للمسح", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            confirmDeleteProfile(idx, current)
        }

        findViewById<Button>(R.id.drawerRecapture).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            activateAutoCaptureMode(openLoginNow = true, showBrowserHelper = false)
        }

        findViewById<Button>(R.id.drawerFillCreds).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            val prof = activeProfile ?: profiles.getOrNull(spinner.selectedItemPosition)
            if (prof != null) {
                injectCredentialsIfPresent(prof, forceToast = true)
            }
        }

        findViewById<Button>(R.id.drawerAddTab).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            val prof = profiles.getOrNull(spinner.selectedItemPosition) ?: return@setOnClickListener
            showAddTabDialog(prof)
        }

        findViewById<Button>(R.id.drawerManageTabs).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            val prof = profiles.getOrNull(spinner.selectedItemPosition) ?: return@setOnClickListener
            showManageTabsDialog(prof)
        }

        findViewById<Button>(R.id.drawerShareProfile).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            val prof = profiles.getOrNull(spinner.selectedItemPosition) ?: return@setOnClickListener
            shareProfileFile(prof)
        }

        findViewById<Button>(R.id.drawerImportProfile).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            importFileLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
        }

        findViewById<Button>(R.id.drawerClearSession).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            setInactiveState(clearWebView = true)
            Toast.makeText(this, "تم مسح الجلسة وإغلاقها", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.drawerShowLogs).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            val msg = if (activityLogs.isEmpty()) {
                "لا توجد عمليات مسجلة بعد"
            } else {
                activityLogs.takeLast(20).joinToString("\n• ", prefix = "• ")
            }
            AlertDialog.Builder(this)
                .setTitle("سجل العمليات")
                .setMessage(msg)
                .setPositiveButton("إغلاق", null)
                .show()
        }
    }

    private fun startBrowserAutoCaptureFlow() {
        val currentClip = readClipboardText()
        if (currentClip.isNotBlank() && currentClip != lastProcessedClipboardText) {
            val parsed = parseSmartProfileText(currentClip)
            if (parsed != null) {
                lastProcessedClipboardText = currentClip
                saveAndActivateImportedProfile(
                    parsed,
                    "تم السحب والحفظ والتفعيل تلقائياً (${parsed.name})"
                )
                return
            }
        }

        activateAutoCaptureMode(openLoginNow = false, showBrowserHelper = true)
        val extractorSnippet = """
            javascript:(function(){var c=document.cookie;var m=(c.match(/(?:^|;\s*)mdk=([^;]*)/)||[])[1]||localStorage.getItem('met_device_key')||'';var d=(c.match(/(?:^|;\s*)device_id=([^;]*)/)||[])[1]||'';var out=JSON.stringify({device_id:d,device_key:m,user_agent:navigator.userAgent});if(navigator.clipboard&&navigator.clipboard.writeText){navigator.clipboard.writeText(out).catch(function(){});}fetch('http://127.0.0.1:$localBridgePort/save',{method:'POST',headers:{'Content-Type':'application/json'},body:out}).catch(function(){});prompt('Z24',out);})();
        """.trimIndent()

        AlertDialog.Builder(this)
            .setTitle("سحب تلقائي من المتصفح داخل HACKER Z24")
            .setMessage(
                "التطبيق الآن في وضع الاستقبال التلقائي (المراقب المحلي + الحافظة).\n\n" +
                    "1. اضغط (نسخ الكود وفتح المتصفح).\n" +
                    "2. داخل المتصفح الذي يعمل بحسابك، شغّل الكود المنسوخ وانسخ النتيجة أو دع المنفذ المحلي يرسلها.\n" +
                    "3. سيقوم HACKER Z24 بسحبها وحفظها وتفعيلها تلقائياً."
            )
            .setPositiveButton("نسخ الكود وفتح المتصفح") { _, _ ->
                clipboardManager.setPrimaryClip(ClipData.newPlainText("Z24_Extractor", extractorSnippet))
                addLog("نسخ كود السحب التلقائي وفتح المتصفح")
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://student.metmans.edu.eg/home")))
            }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    private fun parseSmartProfileText(raw: String): DeviceProfile? {
        try {
            if (raw.startsWith("{")) {
                val obj = JSONObject(raw)
                val p = DeviceProfile.fromJson(obj)
                if (p.deviceKey.isNotBlank() || p.deviceId.isNotBlank()) return p
            }
        } catch (_: Exception) {}

        val mdkRegex = Regex("""(?:^|[;\s"'&=])(?:mdk|device_key|met_device_key)\s*[:=]\s*["']?([a-zA-Z0-9._\-~+/=]{6,})["']?""")
        val devIdRegex = Regex("""(?:^|[;\s"'&=])device_id\s*[:=]\s*["']?([a-zA-Z0-9._\-~+/=]{6,})["']?""")
        val uaRegex = Regex("""(?i)(?:user-agent|ua)\s*[:=]\s*["']?([^\r\n"']+)["']?""")
        val numIdRegex = Regex("""(?:num_id)\s*[:=]\s*["']?(\d{10,16})["']?""")

        val mdk = mdkRegex.find(raw)?.groupValues?.getOrNull(1).orEmpty()
        val devId = devIdRegex.find(raw)?.groupValues?.getOrNull(1).orEmpty()
        val ua = uaRegex.find(raw)?.groupValues?.getOrNull(1)?.trim()
            ?: webView.settings.userAgentString
        val numId = numIdRegex.find(raw)?.groupValues?.getOrNull(1).orEmpty()

        if (mdk.isBlank() && devId.isBlank()) return null

        return DeviceProfile(
            name = "account_${profiles.size + 1}",
            deviceId = devId,
            deviceKey = mdk,
            userAgent = ua,
            numId = numId,
            isOwnAccount = profiles.isEmpty(),
            tabs = mutableListOf(AccountTabItem("الرئيسية", homeUrl))
        )
    }

    private fun saveAndActivateImportedProfile(profile: DeviceProfile, toastMsg: String) {
        profiles.add(profile)
        saveProfiles()
        refreshSpinner(profiles.lastIndex)
        autoCaptureArmed = false
        captureBanner.visibility = View.GONE
        addLog(toastMsg)
        Toast.makeText(this, toastMsg, Toast.LENGTH_LONG).show()
        activateProfileSession(profile)
    }

    private fun confirmDeleteProfile(index: Int, profile: DeviceProfile) {
        AlertDialog.Builder(this)
            .setTitle("مسح البروفايل")
            .setMessage("هل تريد مسح البروفايل (${profile.name}) نهائياً؟")
            .setPositiveButton("مسح") { _, _ ->
                if (activeProfile == profile) {
                    setInactiveState(clearWebView = true)
                }
                profiles.removeAt(index)
                saveProfiles()
                refreshSpinner(if (profiles.isNotEmpty()) 0 else null)
                if (profiles.isEmpty()) {
                    tvDrawerProfileInfo.text = "البروفايل المحدد: -"
                    activateAutoCaptureMode(openLoginNow = true, showBrowserHelper = false)
                }
                addLog("تم مسح البروفايل: ${profile.name}")
                Toast.makeText(this, "تم مسح البروفايل: ${profile.name}", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun setupAccountTabsListener() {
        accountTabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                if (updatingTabsProgrammatically) return
                val url = tab?.tag as? String
                if (!url.isNullOrBlank()) {
                    webView.loadUrl(url)
                    addLog("فتح Tab: ${tab.text}")
                }
            }

            override fun onTabUnselected(tab: TabLayout.Tab?) {}
            override fun onTabReselected(tab: TabLayout.Tab?) {
                val url = tab?.tag as? String
                if (!url.isNullOrBlank()) {
                    webView.loadUrl(url)
                }
            }
        })
    }

    private fun renderAccountTabs(profile: DeviceProfile?) {
        updatingTabsProgrammatically = true
        accountTabLayout.removeAllTabs()
        val tabs = profile?.tabs ?: emptyList()
        if (tabs.isEmpty()) {
            accountTabLayout.visibility = View.GONE
        } else {
            accountTabLayout.visibility = View.VISIBLE
            tabs.forEach { item ->
                val tab = accountTabLayout.newTab().setText(item.title)
                tab.tag = item.url
                accountTabLayout.addTab(tab)
            }
        }
        updatingTabsProgrammatically = false
    }

    private fun updateActivationUi() {
        if (isSessionActive && activeProfile != null) {
            btnToggleActivate.text = "إغلاق (يعمل)"
            btnToggleActivate.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#16A34A"))
            tvStateBadge.text = "يعمل"
            tvStateBadge.setTextColor(Color.parseColor("#4ADE80"))
            tvStateBadge.setBackgroundColor(Color.parseColor("#132A1C"))
            tvSubInfo.text = "نشط الآن: ${activeProfile!!.name}"
            renderAccountTabs(activeProfile)
        } else {
            btnToggleActivate.text = "تفعيل وفتح"
            btnToggleActivate.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#EA580C"))
            tvStateBadge.text = "مغلق"
            tvStateBadge.setTextColor(Color.parseColor("#F87171"))
            tvStateBadge.setBackgroundColor(Color.parseColor("#2A1618"))
            tvSubInfo.text = "الحالة: مغلق"
            renderAccountTabs(null)
        }
    }

    private fun setInactiveState(clearWebView: Boolean) {
        isSessionActive = false
        activeProfile = null
        updateActivationUi()
        if (clearWebView) {
            webView.stopLoading()
            WebStorage.getInstance().deleteAllData()
            CookieManager.getInstance().removeAllCookies {
                CookieManager.getInstance().flush()
            }
            webView.loadUrl("about:blank")
            addLog("تم إغلاق الجلسة وتصفير الكوكيز")
        }
    }

    private fun activateProfileSession(profile: DeviceProfile) {
        autoCaptureArmed = false
        captureBanner.visibility = View.GONE
        webView.stopLoading()
        WebStorage.getInstance().deleteAllData()

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.removeAllCookies {
            webView.settings.userAgentString = profile.userAgent
            val maxAge = 60 * 60 * 24 * 365 * 5
            if (profile.deviceKey.isNotBlank()) {
                cookieManager.setCookie(
                    "https://student.metmans.edu.eg",
                    "mdk=${profile.deviceKey}; path=/; max-age=$maxAge; Secure; SameSite=Lax"
                )
            }
            if (profile.deviceId.isNotBlank()) {
                cookieManager.setCookie(
                    "https://student.metmans.edu.eg",
                    "device_id=${profile.deviceId}; path=/"
                )
            }
            cookieManager.flush()

            activeProfile = profile
            isSessionActive = true
            updateActivationUi()
            val startUrl = profile.tabs.firstOrNull()?.url ?: loginUrl
            webView.loadUrl(startUrl)
            addLog("تم تفعيل وفتح بروفايل: ${profile.name}")
            Toast.makeText(this, "يعمل الآن: ${profile.name}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun activateAutoCaptureMode(openLoginNow: Boolean, showBrowserHelper: Boolean) {
        isSessionActive = false
        activeProfile = null
        autoCaptureArmed = true
        autoSavedThisCycle = false
        updateActivationUi()

        captureBanner.visibility = View.VISIBLE
        tvCaptureTitle.text = "الالتقاط التلقائي نشط"
        tvCaptureStatus.text = if (showBrowserHelper) {
            "في انتظار السحب التلقائي من المتصفح / الحافظة / المنفذ المحلي 127.0.0.1:$localBridgePort"
        } else {
            "سجّل دخولك أو أرسل بيانات الالتقاط وسيتم الحفظ والتفعيل تلقائياً"
        }
        addLog("وضع الالتقاط التلقائي مفعّل")

        if (openLoginNow) {
            CookieManager.getInstance().setAcceptCookie(true)
            webView.loadUrl(loginUrl)
        }
    }

    private fun captureAndAutoSaveProfile() {
        val cookieManager = CookieManager.getInstance()
        cookieManager.flush()
        val cookieStr = cookieManager.getCookie("https://student.metmans.edu.eg") ?: ""
        val cookieMap = cookieStr.split(";")
            .map { it.trim() }
            .filter { it.contains("=") }
            .associate {
                val idx = it.indexOf("=")
                it.substring(0, idx) to it.substring(idx + 1)
            }

        webView.evaluateJavascript("localStorage.getItem('met_device_key')") { lsKey ->
            val cleanLsKey = lsKey?.trim()?.removeSurrounding("\"")?.takeIf { it != "null" }.orEmpty()
            val mdkVal = cookieMap["mdk"].orEmpty().ifBlank { cleanLsKey }
            val devIdVal = cookieMap["device_id"].orEmpty()
            val uaVal = webView.settings.userAgentString

            val profileName = "account_${profiles.size + 1}"
            val captured = DeviceProfile(
                name = profileName,
                deviceId = devIdVal,
                deviceKey = mdkVal,
                userAgent = uaVal,
                isOwnAccount = profiles.isEmpty(),
                tabs = mutableListOf(AccountTabItem("الرئيسية", homeUrl))
            )

            profiles.add(captured)
            saveProfiles()
            refreshSpinner(profiles.lastIndex)

            autoCaptureArmed = false
            captureBanner.visibility = View.GONE
            addLog("تم السحب بنجاح وحفظ الملف تلقائياً ($profileName)")
            Toast.makeText(
                this,
                "تم السحب بنجاح وحفظ الملف تلقائياً ($profileName)",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun formatProfileLabel(p: DeviceProfile): String {
        val tag = if (p.isOwnAccount) "[حسابي]" else "[بروفايل]"
        val fillTag = if (p.numId.isNotBlank() && p.password.isNotBlank()) " • AutoFill" else ""
        val tabTag = if (p.tabs.isNotEmpty()) " • ${p.tabs.size} Tabs" else ""
        return "$tag ${p.name}$fillTag$tabTag"
    }

    private fun loadProfiles(): Boolean {
        profiles.clear()
        if (!profilesStoreFile.exists()) return false
        return try {
            val arr = JSONArray(profilesStoreFile.readText(Charsets.UTF_8))
            for (i in 0 until arr.length()) {
                profiles.add(DeviceProfile.fromJson(arr.getJSONObject(i)))
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun saveProfiles() {
        if (profiles.isEmpty()) {
            if (profilesStoreFile.exists()) profilesStoreFile.delete()
            return
        }
        val arr = JSONArray()
        profiles.forEach { arr.put(it.toJson()) }
        profilesStoreFile.writeText(arr.toString(2), Charsets.UTF_8)
    }

    private fun refreshSpinner(selectIndex: Int? = null) {
        adapter.clear()
        adapter.addAll(profiles.map { formatProfileLabel(it) })
        adapter.notifyDataSetChanged()
        if (selectIndex != null && selectIndex in profiles.indices) {
            spinner.setSelection(selectIndex)
            tvDrawerProfileInfo.text = "البروفايل المحدد: ${profiles[selectIndex].name}"
        }
    }

    private fun showProfileEditorDialog(existing: DeviceProfile?) {
        val scroll = ScrollView(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 24, 40, 12)
        }

        val etName = EditText(this).apply {
            hint = "اسم الحساب"
            setText(existing?.name ?: "account_${profiles.size + 1}")
        }
        val etNumId = EditText(this).apply {
            hint = "الرقم القومي (للملء التلقائي)"
            setText(existing?.numId ?: "")
        }
        val etPassword = EditText(this).apply {
            hint = "كلمة المرور (للملء التلقائي)"
            setText(existing?.password ?: "")
        }
        val etDeviceId = EditText(this).apply {
            hint = "device_id"
            setText(existing?.deviceId ?: "")
        }
        val etDeviceKey = EditText(this).apply {
            hint = "device_key / mdk"
            setText(existing?.deviceKey ?: "")
        }
        val etUserAgent = EditText(this).apply {
            hint = "User-Agent"
            setText(existing?.userAgent ?: webView.settings.userAgentString)
        }
        val cbOwn = CheckBox(this).apply {
            text = "حسابي الأساسي"
            isChecked = existing?.isOwnAccount ?: false
        }

        container.addView(etName)
        container.addView(etNumId)
        container.addView(etPassword)
        container.addView(etDeviceId)
        container.addView(etDeviceKey)
        container.addView(etUserAgent)
        container.addView(cbOwn)
        scroll.addView(container)

        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "إضافة بروفايل جديد" else "تعديل البروفايل")
            .setView(scroll)
            .setPositiveButton("حفظ") { _, _ ->
                val name = etName.text.toString().trim().ifEmpty { "account_${profiles.size + 1}" }
                val updated = DeviceProfile(
                    name = name,
                    deviceId = etDeviceId.text.toString().trim(),
                    deviceKey = etDeviceKey.text.toString().trim(),
                    userAgent = etUserAgent.text.toString().trim(),
                    numId = etNumId.text.toString().trim(),
                    password = etPassword.text.toString(),
                    isOwnAccount = cbOwn.isChecked,
                    tabs = existing?.tabs ?: mutableListOf(AccountTabItem("الرئيسية", homeUrl))
                )
                if (existing != null) {
                    val idx = profiles.indexOf(existing)
                    if (idx >= 0) profiles[idx] = updated else profiles.add(updated)
                } else {
                    profiles.add(updated)
                }
                saveProfiles()
                val targetIdx = profiles.indexOf(updated).coerceAtLeast(0)
                refreshSpinner(targetIdx)
                if (activeProfile == existing) {
                    activeProfile = updated
                    updateActivationUi()
                }
                captureBanner.visibility = View.GONE
                addLog("حفظ البروفايل: $name")
                Toast.makeText(this, "تم حفظ البروفايل: $name", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun showAddTabDialog(profile: DeviceProfile) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 24, 40, 12)
        }
        val etTitle = EditText(this).apply { hint = "اسم الـ Tab (مثال: الدرجات أو المحاضرات)" }
        val etUrl = EditText(this).apply {
            hint = "الرابط الكامل أو المسار"
            setText(webView.url ?: homeUrl)
        }
        container.addView(etTitle)
        container.addView(etUrl)

        AlertDialog.Builder(this)
            .setTitle("إضافة Tab لحساب ${profile.name}")
            .setView(container)
            .setPositiveButton("إضافة") { _, _ ->
                val title = etTitle.text.toString().trim().ifEmpty { "Tab ${profile.tabs.size + 1}" }
                var rawUrl = etUrl.text.toString().trim()
                if (rawUrl.isBlank()) rawUrl = homeUrl
                if (rawUrl.startsWith("/")) rawUrl = "https://student.metmans.edu.eg$rawUrl"
                profile.tabs.add(AccountTabItem(title, rawUrl))
                saveProfiles()
                refreshSpinner(profiles.indexOf(profile).coerceAtLeast(0))
                if (isSessionActive && activeProfile == profile) {
                    renderAccountTabs(profile)
                }
                addLog("أضاف Tab ($title) لحساب ${profile.name}")
                Toast.makeText(this, "تمت إضافة Tab: $title", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun showManageTabsDialog(profile: DeviceProfile) {
        if (profile.tabs.isEmpty()) {
            Toast.makeText(this, "لا توجد Tabs مضافة لهذا الحساب بعد", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = profile.tabs.mapIndexed { i, t -> "${i + 1}. ${t.title} (${t.url})" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("اضغط على Tab لحذفه (${profile.name})")
            .setItems(labels) { _, which ->
                val removed = profile.tabs.removeAt(which)
                saveProfiles()
                refreshSpinner(profiles.indexOf(profile).coerceAtLeast(0))
                if (isSessionActive && activeProfile == profile) {
                    renderAccountTabs(profile)
                }
                addLog("حذف Tab (${removed.title}) من ${profile.name}")
                Toast.makeText(this, "تم حذف Tab: ${removed.title}", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    private fun injectCredentialsIfPresent(profile: DeviceProfile, forceToast: Boolean = false) {
        if (profile.numId.isBlank() && profile.password.isBlank()) {
            if (forceToast) {
                Toast.makeText(this, "أضف الرقم القومي أو كلمة المرور من القائمة الجانبية أولاً", Toast.LENGTH_SHORT).show()
            }
            return
        }
        val escNum = JSONObject.quote(profile.numId)
        val escPass = JSONObject.quote(profile.password)
        val js = """
            (function() {
                var n = document.querySelector('input[name="num_id"]');
                var p = document.querySelector('input[name="password"]');
                if (n && $escNum) {
                    n.value = $escNum;
                    n.dispatchEvent(new Event('input', { bubbles: true }));
                    n.dispatchEvent(new Event('change', { bubbles: true }));
                }
                if (p && $escPass) {
                    p.value = $escPass;
                    p.dispatchEvent(new Event('input', { bubbles: true }));
                    p.dispatchEvent(new Event('change', { bubbles: true }));
                }
            })();
        """.trimIndent()

        webView.evaluateJavascript(js) {
            if (forceToast) {
                Toast.makeText(this, "تم ملء البيانات لحساب ${profile.name}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun shareProfileFile(profile: DeviceProfile) {
        val shareDir = File(cacheDir, "profiles").apply { mkdirs() }
        val safeName = profile.name.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val file = File(shareDir, "${safeName}_z24.json")
        file.writeText(profile.toJson().toString(2), Charsets.UTF_8)

        val uri = FileProvider.getUriForFile(
            this,
            "${applicationContext.packageName}.fileprovider",
            file
        )

        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/json"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        addLog("مشاركة ملف بروفايل: ${profile.name}")
        startActivity(Intent.createChooser(shareIntent, "إرسال بروفايل HACKER Z24"))
    }

    private fun importProfileFromUri(uri: Uri) {
        try {
            val content = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            if (content.isNullOrBlank()) return
            val imported = DeviceProfile.fromJson(JSONObject(content))
            saveAndActivateImportedProfile(imported, "تم استيراد وحفظ وتفعيل البروفايل: ${imported.name}")
        } catch (_: Exception) {
            Toast.makeText(this, "تعذر قراءة الملف", Toast.LENGTH_SHORT).show()
        }
    }

    private fun addLog(entry: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        activityLogs.add("[$time] $entry")
    }
}

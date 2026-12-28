package app.signown

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Bundle
import android.util.Base64
import android.view.WindowManager
import android.webkit.*
import androidx.biometric.BiometricPrompt
import androidx.biometric.BiometricManager.Authenticators
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import app.signown.crypto.*
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.ByteArrayInputStream

class MainActivity : FragmentActivity() {
    private val origin = "https://appassets.androidplatform.net"
    private lateinit var web: WebView
    private val keys by lazy { SignOwnKeystore("signown_offline_v2", allowCredential = true) }
    private var unlocked = false
    private var chooser: ValueCallback<Array<Uri>>? = null
    private var camera: PermissionRequest? = null
    private var export: Pair<Int,ByteArray>? = null
    private val open = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        chooser?.onReceiveValue(it.toTypedArray())
        chooser = null
    }
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) camera?.grant(arrayOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE)) else camera?.deny()
        camera = null
    }
    private val save = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val (id, bytes) = export ?: return@registerForActivityResult
        export = null
        lifecycleScope.launch {
            try {
                val uri = result.data?.data ?: error("Save cancelled")
                withContext(Dispatchers.IO) {
                    requireNotNull(contentResolver.openOutputStream(uri,"wt")).use { it.write(bytes) }
                }
                reply(id,"Saved")
            } catch (e: Exception) { reply(id,"",e.message ?: "Save failed") }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        web = WebView(this)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(web) { v, insets ->
            val bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left,bars.top,bars.right,bars.bottom)
            insets
        }
        web.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = true
            cacheMode = WebSettings.LOAD_NO_CACHE
        }
        web.webViewClient = object: WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url
                if (!url.toString().startsWith("$origin/")) return null
                val path = url.path.orEmpty().trimStart('/')
                val mime = when(path.substringAfterLast('.')) {
                    "js" -> "application/javascript"
                    "css" -> "text/css"
                    "html" -> "text/html"
                    else -> "application/octet-stream"
                }
                return WebResourceResponse(mime,"UTF-8", runCatching { assets.open(path) }.getOrElse { ByteArrayInputStream(byteArrayOf()) })
            }
        }
        web.webChromeClient = object: WebChromeClient() {
            override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                chooser?.onReceiveValue(null)
                chooser = callback
                open.launch(arrayOf("*/*"))
                return true
            }
            override fun onPermissionRequest(request: PermissionRequest) {
                if (request.origin.host != "appassets.androidplatform.net" || PermissionRequest.RESOURCE_VIDEO_CAPTURE !in request.resources) return request.deny()
                camera = request
                permission.launch(android.Manifest.permission.CAMERA)
            }
        }
        web.addJavascriptInterface(Bridge(), "Phone")
        setContentView(web)
        web.loadUrl("$origin/index.html")
    }

    private fun reply(id: Int, value: String, error: String = "") {
        web.evaluateJavascript("window.receive($id,${JSONObject.quote(value)},${JSONObject.quote(error)})",null)
    }

    private inner class Bridge {
        @JavascriptInterface fun send(message: String) {
            val data = JSONObject(message)
            val id = data.getInt("id")
            val arg = data.optString("value")
            val name = data.optString("name")
            lifecycleScope.launch {
                try {
                    val op = data.getString("op")
                    if(op !in setOf("exists","lock","unlock")) check(unlocked) { "Unlock the vault first" }
                    val result = when(op) {
                        "lock" -> { unlocked = false; "" }
                        "exists" -> if (java.io.File(filesDir,"vault/mobile_index.enc").exists() || java.io.File(filesDir,"vault/signature.png.enc").exists()) "yes" else ""
                        "unlock" -> {
                            val prompt = BiometricPrompt(this@MainActivity,object: BiometricPrompt.AuthenticationCallback() {
                                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { unlocked = true; reply(id,"ok") }
                                override fun onAuthenticationError(errorCode:Int,errString:CharSequence) { reply(id,"",errString.toString()) }
                            })
                            prompt.authenticate(BiometricPrompt.PromptInfo.Builder().setTitle("Unlock SignOwn")
                                .setAllowedAuthenticators(Authenticators.BIOMETRIC_WEAK or Authenticators.DEVICE_CREDENTIAL).build())
                            return@launch
                        }
                        "browser" -> {
                            val url = Uri.parse(arg)
                            require(url.scheme == "https" && url.path == "/oauth/authorize")
                            startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,url))
                            ""
                        }
                        "public" -> withContext(Dispatchers.IO) {
                            if (java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.containsAlias("signown_offline_v2").not()) keys.generateSigningKey()
                            Base64.encodeToString(keys.getCertificate().publicKey.encoded,Base64.NO_WRAP)
                        }
                        "approve" -> {
                            check(android.os.Build.VERSION.SDK_INT >= 30 || BiometricSigner.isStrongBiometricAvailable(this@MainActivity)) { "Enroll a strong biometric in Android settings." }
                            when(val r = BiometricSigner.signBytesWithBiometric(this@MainActivity,keys,Base64.decode(arg,0),"SignOwn",name.take(80),allowCredential = true)) {
                                is BiometricSigner.BytesResult.Signed -> Base64.encodeToString(r.derBytes,Base64.NO_WRAP)
                                is BiometricSigner.BytesResult.Cancelled -> error(r.message)
                                else -> error("Biometric enrollment changed. Signing key invalidated.")
                            }
                        }
                        "export" -> {
                            check(export == null)
                            export = id to Base64.decode(arg,0)
                            save.launch(android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT).apply {
                                addCategory(android.content.Intent.CATEGORY_OPENABLE)
                                type = data.getString("mime")
                                putExtra(android.content.Intent.EXTRA_TITLE,name)
                            })
                            return@launch
                        }
                        else -> withContext(Dispatchers.IO) {
                            require(name.matches(Regex("[a-zA-Z0-9_-]{1,64}")))
                            val vault = SignatureVault(applicationContext,"mobile_$name")
                            when(data.getString("op")) {
                                "legacy" -> SignatureVault(applicationContext).loadSignaturePng()?.let { Base64.encodeToString(it,Base64.NO_WRAP) }.orEmpty()
                                "read" -> vault.loadSignaturePng()?.decodeToString().orEmpty()
                                "write" -> { vault.saveSignaturePng(arg.toByteArray()); "" }
                                "delete" -> { vault.deleteSignature(); "" }
                                else -> error("Unknown operation")
                            }
                        }
                    }
                    reply(id,result)
                } catch(e: Exception) { reply(id,"",e.message ?: "Device operation failed") }
            }
        }
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }
}

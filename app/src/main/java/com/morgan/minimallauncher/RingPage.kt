package com.morgan.minimallauncher

import android.annotation.SuppressLint
import android.app.Activity
import android.net.Uri
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.widget.FrameLayout
import org.json.JSONObject

/**
 * Ring's real sign-in page, on the TV. If you typed your details on your phone they're filled in here and the page's own
 * button is picked out, so all that's left is pressing OK; the pressing is always yours. Details only ever go into
 * oauth.ring.com, and are forgotten when this closes. Main thread only.
 */
@SuppressLint("SetJavaScriptEnabled")
internal class RingPage(private val a: Activity, private val root: FrameLayout, at: Int, private val visit: RingVisit, private val events: Events) {
    interface Events {
        /** What the page is asking for now ("email", "password", "code", or "" for anything else) and anything it's complaining about. */
        fun onStep(step: String, problem: String)
        /** Ring has let you in; [code] is null if its answer made no sense. */
        fun onBack(code: String?)
        fun onBroken(why: String)
    }

    private val web = WebView(a)
    private var typed = emptyMap<String, String>()
    private var turn = 0
    private var stale = ""
    private var last: Pair<String, String>? = null
    private var over = false

    init {
        web.setBackgroundColor(0xFF000000.toInt())
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.allowFileAccess = false
        @Suppress("DEPRECATION") run { web.settings.saveFormData = false }
        web.isFocusable = true; web.isFocusableInTouchMode = true
        web.webViewClient = object : android.webkit.WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                if (visit.isBack(url.toString())) { if (!over) { over = true; val code = visit.code(url.toString()); root.post { events.onBack(code) } }; return true }
                return !ours(url)          // nowhere but Ring
            }
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) { if (request.isForMainFrame) broken("error ${error.errorCode}") }
            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, answer: WebResourceResponse) { if (request.isForMainFrame) broken("${answer.statusCode}") }
            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean { broken("web engine stopped"); return true }
        }
        root.addView(web, at, FrameLayout.LayoutParams(-1, -1))
        web.requestFocus()
        web.loadUrl(visit.page)
        look()
    }

    private fun ours(u: Uri) = u.scheme == "https" && (u.host == "ring.com" || u.host.orEmpty().endsWith(".ring.com"))
    private fun broken(why: String) { if (!over) { over = true; root.post { events.onBroken(why) } } }

    /** Details from the phone, to fill in as the page asks for each. */
    fun fill(email: String, password: String, code: String?) {
        typed = mapOf("email" to email, "password" to password, "code" to code.orEmpty()).filterValues { it.isNotEmpty() }
        turn++; stale = last?.second.orEmpty(); last = null
    }

    private fun look() {
        if (over) return
        if (web.url?.let { Uri.parse(it).host } == "oauth.ring.com") web.evaluateJavascript("($LOOK)(${JSONObject(typed)},$turn)") { said ->
            if (over) return@evaluateJavascript
            val o = try { JSONObject(org.json.JSONTokener(said).nextValue().toString()) } catch (e: org.json.JSONException) { return@evaluateJavascript }
            val step = o.optString("step")
            val red = o.optString("red")
            if (step.isEmpty() || red.isEmpty()) stale = ""
            // From here on nothing on the screen can be photographed or recorded.
            if (step == "password" || step == "code") a.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            val now = step to if (red == stale) "" else red
            if (now != last) { last = now; events.onStep(now.first, now.second) }
        }
        web.postDelayed({ look() }, 500)
    }

    fun close() {
        over = true; typed = emptyMap()
        root.removeView(web)
        web.loadUrl("about:blank"); web.clearHistory(); web.destroy()
        a.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        // Leave nothing of the sign-in behind in the TV's web engine.
        val jar = CookieManager.getInstance()
        for (name in jar.getCookie(RingVisit.SITE).orEmpty().split(';').map { it.substringBefore('=').trim() }.filter { it.isNotEmpty() })
            for (where in listOf("", "; Domain=ring.com", "; Domain=oauth.ring.com")) jar.setCookie(RingVisit.SITE, "$name=; Max-Age=0; Path=/; Secure$where")
        jar.flush()
    }

    private companion object {
        /** Looks at the page: which box it's showing and any words in red. Fills that box in once per turn, then moves to the button. */
        const val LOOK = """function(typed,turn){
            if(location.host!=='oauth.ring.com')return {step:'',red:''};
            var seen=function(e){return e.offsetParent!==null&&!e.disabled};
            var all=function(s){return [].filter.call(document.querySelectorAll(s),seen)};
            var code=all('input[name=twoFA],input[autocomplete=one-time-code],#one-time-code')[0],pass=all('input[type=password]')[0],mail=all('input[type=email],input[name=username]')[0];
            var step=code?'code':pass?'password':mail?'email':'',box=code||pass||mail,mark=step+turn;
            if(box&&typed[step]){
                if(window.tvFilled!==mark){
                    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set.call(box,typed[step]);
                    box.dispatchEvent(new Event('input',{bubbles:true}));window.tvFilled=mark;
                }else if(window.tvReady!==mark){
                    var go=all('button[type=submit]').filter(function(b){return b.innerText.trim()}).pop();
                    if(go){go.focus();if(document.activeElement===go)window.tvReady=mark}
                }
            }
            var red='';
            [].some.call(document.querySelectorAll('p,span,div,label'),function(e){
                if(e.children.length||e.offsetParent===null)return false;
                var t=(e.innerText||'').trim(),c=getComputedStyle(e).color.match(/\d+/g);
                if(!t||!c||!(c[0]>170&&c[0]-c[1]>60&&c[0]-c[2]>60))return false;
                red=t;return true});
            return {step:step,red:red}}"""
    }
}

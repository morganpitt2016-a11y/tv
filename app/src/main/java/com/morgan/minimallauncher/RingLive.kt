package com.morgan.minimallauncher

import android.annotation.SuppressLint
import android.content.Context
import android.content.MutableContextWrapper
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONObject

/**
 * One live call to a doorbell and the view it plays in. It isn't tied to a screen, so the picture in Control Centre can
 * become the full-screen one without hanging up and ringing again. Main thread only; [end] it when nobody's looking,
 * since it uses the doorbell's battery.
 */
internal class RingLive(c: Context, val cam: Ring.Camera, private var events: Events?) {
    interface Events {
        fun onPlaying(width: Int, height: Int)
        /** It's over. [log] is for the TV's log. */
        fun onOver(e: Exception?, log: String)
    }

    private val app = c.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val startedAt = SystemClock.uptimeMillis()
    private var call: RingCall? = null
    private var over = false
    private var size: Pair<Int, Int>? = null
    val playing get() = size != null && !over
    /** The TV's own web engine plays the call; the page is ours, and it only ever sees the video, never the sign-in. */
    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    val view = WebView(MutableContextWrapper(app)).apply {
        isFocusable = false; isFocusableInTouchMode = false
        setBackgroundColor(0); alpha = 0f
        settings.javaScriptEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        addJavascriptInterface(Page(), "tv")
        webViewClient = object : android.webkit.WebViewClient() {
            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean { stop(null, "web engine gone"); return true }
        }
        loadDataWithBaseURL("https://localhost/", Ring.video(app).let { (f, ms) -> PAGE.replace("'FORMAT'", "'$f'").replace("hold=HOLD", "hold=$ms").replace("'OWN'", "'${Ring.decoder(app)}'") }, "text/html", "utf-8", null)
    }

    init { main.postDelayed({ if (size == null) stop(null, "no picture after 25 s") }, 25_000) }

    /** Whoever's looking now. They hear straight away if it's already playing. */
    fun watchedBy(e: Events?) { events = e; size?.let { (w, h) -> if (!over) e?.onPlaying(w, h) } }
    fun sound(on: Boolean) { if (!over) view.evaluateJavascript("sound($on)", null) }
    /** Fills its space (a small tile), or shows everything (full screen). */
    fun fill(on: Boolean) { if (!over) view.evaluateJavascript("fit('${if (on) "cover" else "contain"}')", null) }

    fun end() {
        if (over) return
        over = true; events = null
        call?.stop(); call = null
        (view.parent as? ViewGroup)?.removeView(view)
        view.loadUrl("about:blank"); view.destroy()
        if (handed === this) handed = null
    }

    private fun stop(e: Exception?, log: String) { if (over) return; val to = events; end(); to?.onOver(e, log) }

    /** What the page can tell us. Called off the main thread. */
    private inner class Page {
        private val early = ArrayList<Pair<String, Int>>()
        private fun ui(block: () -> Unit) = main.post { if (!over) block() }
        @JavascriptInterface fun offer(sdp: String) = Bg.run {
            val ticket = try { Ring.ticket(app) } catch (e: Exception) { ui { stop(e, "ticket: ${e.message}") }; return@run }
            ui {
                call = RingCall(ticket, cam.id, sdp, object : RingCall.Events {
                    override fun onAnswer(sdp: String) { if (!over) view.evaluateJavascript("answer(${JSONObject.quote(sdp)})", null) }
                    override fun onIce(candidate: String, line: Int) { if (!over) view.evaluateJavascript("ice(${JSONObject.quote(candidate)},$line)", null) }
                    override fun onEnd(why: String?) = stop(null, "ended: $why")
                }).also { it.start() }
                early.forEach { (c, l) -> call?.ice(c, l) }; early.clear()
            }
        }
        @JavascriptInterface fun ice(candidate: String, line: Int) { ui { call?.ice(candidate, line) ?: early.add(candidate to line) } }
        @JavascriptInterface fun playing(w: Int, h: Int) { ui {
            if (size != null) return@ui
            size = w to h
            Diag.send(app, "ring", "live: first picture after ${SystemClock.uptimeMillis() - startedAt} ms, ${w}x$h")
            events?.onPlaying(w, h)
        } }
        @JavascriptInterface fun picture(jpg: String) = Bg.run { Ring.savePicture(app, cam.id, Base64.decode(jpg.substringAfter(','), Base64.DEFAULT)) }
        /** How the video is doing, for the TV's log: sizes and rates only. */
        @JavascriptInterface fun stats(line: String) { ui { Diag.send(app, "ring", "video: ${line.take(600)}") } }
        @JavascriptInterface fun lost(state: String) { ui { stop(null, "page: $state") } }
    }

    companion object {
        /** On its way from the tile to the full screen. */
        private var handed: RingLive? = null

        /** Lets go of [live] for the full screen to pick up; if it doesn't, the call ends. */
        fun hand(live: RingLive) {
            handed = live; live.events = null
            (live.view.parent as? ViewGroup)?.removeView(live.view)
            live.main.postDelayed({ if (handed === live) live.end() }, 4_000)
        }
        fun take(camera: Long): RingLive? { val h = handed ?: return null; handed = null; return if (!h.over && h.cam.id == camera) h else { h.end(); null } }

        /** The whole page: one video, and a call that only receives. */
        private val PAGE = """<!doctype html><html><body style="margin:0;background:#000;overflow:hidden">
<video id="v" autoplay playsinline muted style="position:absolute;width:100vw;height:100vh;object-fit:contain"></video><video id="o" autoplay playsinline muted style="position:absolute;width:100vw;height:100vh;object-fit:contain;visibility:hidden"></video>
<script type="text/plain" id="w">let out=null,dec=null,kind='',wait=true,errs=0,hold=250,off=null,last=null,first=0,busy=false,buf=[],n={fed:0,shown:0,late:0,over:0},why='',tx=null;
function nals(u){const r=[];let i=0,s=-1;while(i+2<u.length){if(u[i+2]>1)i+=3;else if(!u[i]&&!u[i+1]&&u[i+2]===1){if(s>=0)r.push([s,i]);s=i+3;i+=3}else i++}if(s>=0)r.push([s,u.length]);return r}
const isHevc=u=>{const x=nals(u)[0];return x&&[0x40,0x42,0x46].includes(u[x[0]])};
function gone(e){errs++;why=(''+e).slice(0,120);try{dec&&dec.close()}catch(e){}dec=null;wait=true;if(errs>3)postMessage({own:false});else if(tx)tx.sendKeyFrameRequest().catch(()=>{})}
function open(u,m){const hevc=isHevc(u),s=nals(u).find(x=>(u[x[0]]&31)===7),hex=v=>v.toString(16).padStart(2,'0'),c=hevc?'hev1.1.6.L153.B0':'avc1.'+(s?hex(u[s[0]+1])+hex(u[s[0]+2])+hex(u[s[0]+3]):'42e01f'),k=c+' '+(m.width||0)+'x'+(m.height||0);
if(dec&&k===kind)return;if(dec)try{dec.close()}catch(e){}kind=k;
dec=new VideoDecoder({output:f=>{const done=()=>f.close();if(out)out.write(f).then(done,done);else done();if(!n.shown++)postMessage({own:true})},error:gone});
const g={codec:c,optimizeForLatency:true};if(m.width){g.codedWidth=m.width;g.codedHeight=m.height}if(!hevc)g.avc={format:'annexb'};dec.configure(g)}
const after=(a,b)=>(a-b)|0;
// Pictures go in one at a time, in order, evenly spaced: a late one moves the whole picture later rather than being thrown away.
function pump(){if(busy||!buf.length)return;const x=buf[0],now=performance.now();if(off===null){off=now+hold;first=x.t}const due=off+after(x.t,first)/90;if(due>now+4){busy=true;setTimeout(()=>{busy=false;pump()},Math.min(due-now,500));return}
if(now-due>20)off+=now-due-20;buf.shift();last=x.t;try{if(x.key)open(x.u,x.m);if(dec&&(x.key||!wait)){if(dec.decodeQueueSize>40){n.over++;wait=true}else{wait=false;dec.decode(new EncodedVideoChunk({type:x.key?'key':'delta',timestamp:Math.round(after(x.t,first)/.09),data:x.u}));n.fed++}}}catch(e){gone(e)}pump()}
onmessage=e=>{if(e.data.sink)out=e.data.sink.getWriter();if(e.data.ask)postMessage({say:'own '+[kind,'in '+n.fed,'shown '+n.shown,'late '+n.late,'over '+n.over,'errors '+errs+' '+why,'waiting '+buf.length+'+'+(dec?dec.decodeQueueSize:0)].join(' · ')})};
onrtctransform=e=>{const t=tx=e.transformer;t.readable.pipeThrough(new TransformStream({transform(f,c){try{const m=f.getMetadata(),key=f.type==='key';const u=new Uint8Array(f.data);if(/26[45]/.test(m.mimeType||'H264')){const x={t:(m.rtpTimestamp??f.timestamp)|0,key,m,u:u.slice()};if(last!==null&&after(x.t,last)<=0)n.late++;else{let i=buf.length;while(i&&after(buf[i-1].t,x.t)>0)i--;buf.splice(i,0,x);pump()}}}catch(e){errs++;why=''+e}c.enqueue(f)}})).pipeTo(t.writable).catch(()=>{})}</script><script>
const v=document.getElementById('v'),ms=new MediaStream(),late=[];let said=false;
const pc=new RTCPeerConnection({iceServers:['stun:stun.kinesisvideo.us-east-1.amazonaws.com:443','stun:stun.kinesisvideo.us-east-2.amazonaws.com:443','stun:stun.kinesisvideo.us-west-2.amazonaws.com:443','stun:stun.l.google.com:19302'].map(u=>({urls:u}))});
pc.addTransceiver('audio',{direction:'recvonly'});const vt=pc.addTransceiver('video',{direction:'recvonly'}),want='FORMAT',hold=HOLD;
try{if(want){const a=RTCRtpReceiver.getCapabilities('video').codecs,is=(x,n)=>x.mimeType.toLowerCase()==='video/'+n;if(a.some(x=>is(x,want)))vt.setCodecPreferences(a.filter(x=>[want,'rtx','red','ulpfec'].some(n=>is(x,n))))}}catch(e){}
try{if(hold)pc.getTransceivers().forEach(t=>t.receiver.jitterBufferTarget=hold)}catch(e){}
/* Left to the web engine, this TV loses 9 of the doorbell's pictures a second and shows 7. The chip itself is quick (74 a second), so we decode them ourselves and hand them to a video of our own; drawing them on a canvas takes a quarter of a second each. OWN is own or plain. */
const o=document.getElementById('o'),own='OWN';let wk=null;
try{if(own!=='plain'&&window.RTCRtpScriptTransform){wk=new Worker(URL.createObjectURL(new Blob([document.getElementById('w').textContent],{type:'text/javascript'})));wk.onerror=e=>tv.stats('own failed: '+e.message);
wk.onmessage=e=>{const d=e.data;if(d.say)tv.stats(d.say);if('own' in d){o.style.visibility=d.own?'visible':'hidden';v.style.opacity=d.own?0:1;v.srcObject=d.own?new MediaStream(ms.getAudioTracks()):ms;v.play().catch(()=>{})}};
{const g=new MediaStreamTrackGenerator({kind:'video'});o.srcObject=new MediaStream([g]);wk.postMessage({sink:g.writable},[g.writable])}vt.receiver.transform=new RTCRtpScriptTransform(wk)}else if(own!=='plain')tv.stats('own: not on this TV')}catch(e){tv.stats('own failed: '+e)}
let was=null;async function look(){if(wk)wk.postMessage({ask:1});const r=[...(await pc.getStats()).values()],i=r.find(x=>x.type==='inbound-rtp'&&x.kind==='video');if(!i)return;
const p=r.find(x=>x.type==='candidate-pair'&&x.nominated)||{},c=r.find(x=>x.id===i.codecId)||{},lc=r.find(x=>x.id===p.localCandidateId)||{},rc=r.find(x=>x.id===p.remoteCandidateId)||{},rs=r.find(x=>x.type==='remote-outbound-rtp'&&x.kind==='video')||{},o=was||{timestamp:i.timestamp-1e4,bytesReceived:0,packetsReceived:0,packetsLost:0,framesDecoded:0,qpSum:0},s=(i.timestamp-o.timestamp)/1000,g=i.packetsReceived-o.packetsReceived,l=i.packetsLost-o.packetsLost,f=i.framesDecoded-o.framesDecoded;was=i;
tv.stats([c.mimeType,c.sdpFmtpLine,i.frameWidth+'x'+i.frameHeight,Math.round((i.bytesReceived-o.bytesReceived)*8/s/1000)+' kbps',(f/s).toFixed(1)+' fps','lost '+l+' of '+(g+l),'Ring sent '+(rs.packetsSent??'?')+', here '+i.packetsReceived,'resent '+(i.retransmittedPacketsReceived||0),'asked '+i.nackCount+'/'+i.pliCount,'dropped '+i.framesDropped,'freezes '+i.freezeCount+' '+(i.totalFreezesDuration||0).toFixed(1)+'s','quality '+(f&&i.qpSum?Math.round((i.qpSum-(o.qpSum||0))/f):'?'),'held '+Math.round(1000*i.jitterBufferDelay/Math.max(1,i.jitterBufferEmittedCount))+'ms','trip '+Math.round(1000*(p.currentRoundTripTime||0))+'ms',lc.candidateType+'>'+rc.candidateType+' '+lc.protocol,i.decoderImplementation].join(' · '))}
pc.ontrack=e=>{ms.addTrack(e.track);if(!v.srcObject)v.srcObject=ms;v.play().catch(()=>{})};
pc.onicecandidate=e=>{if(e.candidate&&e.candidate.candidate)tv.ice(e.candidate.candidate,e.candidate.sdpMLineIndex||0)};
pc.onconnectionstatechange=()=>{if(pc.connectionState==='failed')tv.lost('failed')};
function shot(){const v=[o,document.getElementById('v')].find(x=>x.videoWidth);if(!v)return;const c=document.createElement('canvas');c.width=Math.min(1280,v.videoWidth);c.height=Math.round(c.width*v.videoHeight/v.videoWidth);c.getContext('2d').drawImage(v,0,0,c.width,c.height);tv.picture(c.toDataURL('image/jpeg',.85))}
for(const x of [v,o])for(const k of ['timeupdate','resize'])x.addEventListener(k,()=>{if(!said&&x.videoWidth){said=true;tv.playing(x.videoWidth,x.videoHeight);setTimeout(shot,1500);setTimeout(look,1e4);setTimeout(look,25e3);setInterval(shot,30000)}});
function fit(x){v.style.objectFit=x;o.style.objectFit=x}
function sound(on){v.muted=!on;v.play().catch(()=>{})}
function ice(c,i){const x={candidate:c,sdpMLineIndex:i};if(pc.remoteDescription)pc.addIceCandidate(x).catch(()=>{});else late.push(x)}
function answer(s){const at=s.indexOf('m=video');tv.stats('answer '+s.slice(at<0?0:at).split(/\r?\n/).filter(x=>/^(b=|a=(rtpmap|fmtp|rtcp-fb))/.test(x)).join(' | '));pc.setRemoteDescription({type:'answer',sdp:s}).then(()=>late.splice(0).forEach(x=>pc.addIceCandidate(x).catch(()=>{}))).catch(e=>tv.lost('answer '+e.name))}
pc.createOffer().then(o=>pc.setLocalDescription(o).then(()=>tv.offer(o.sdp))).catch(e=>tv.lost('offer '+e.name));
</script></body></html>"""
    }
}

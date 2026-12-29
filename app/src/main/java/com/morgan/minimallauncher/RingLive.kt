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
<video id="v" autoplay playsinline muted style="position:absolute;width:100vw;height:100vh;object-fit:contain"></video><canvas id="o" style="position:absolute;width:100vw;height:100vh;object-fit:contain;visibility:hidden"></canvas>
<script type="text/plain" id="w">let mode='own',cv=null,ctx=null,dec=null,kind='',wait=true,errs=0,hold=250,off=null,last=null,first=0,busy=false,buf=[],n={fed:0,shown:0,late:0,over:0},about='',why='',tx=null;
function nals(u){const r=[];let i=0,s=-1;while(i+2<u.length){if(u[i+2]>1)i+=3;else if(!u[i]&&!u[i+1]&&u[i+2]===1){if(s>=0)r.push([s,i]);s=i+3;i+=3}else i++}if(s>=0)r.push([s,u.length]);return r}
// An H.265 stream's own note of how many pictures a decoder should hold back. Doorbells send them in order, so: none.
function eager(u,a,b){let e=b;while(e>a&&!u[e-1])e--;const r=[];for(let i=a,z=0;i<e;i++){if(z>=2&&u[i]===3){z=0;continue}r.push(u[i]);z=u[i]?0:z+1}
let p=16;const bit=()=>r[p>>3]>>(7-(p++&7))&1,bits=k=>{let v=0;while(k--)v=v*2+bit();return v},ue=()=>{let z=0;while(z<32&&!bit())z++;return z?2**z-1+bits(z):0};
bits(4);const m=bits(3);p+=1+96;const f=[];if(m)for(let i=0;i<8;i++)f.push(i<m?[bit(),bit()]:[p+=2,0].map(()=>0));f.forEach(x=>{p+=88*x[0]+8*x[1]});
ue();if(ue()===3)p++;const w=ue(),h=ue();if(bit()){ue();ue();ue();ue()}ue();ue();ue();const all=bit(),at=p,o=[];for(let i=all?0:m;i<=m;i++)o.push([ue(),ue(),ue()]);
about=w+'x'+h+' keeps '+o.map(x=>x.join('/')).join(' ');const out=[],put=(v,k)=>{while(k--)out.push(v>>k&1)},pue=v=>{const k=(v+1).toString(2).length;put(0,k-1);put(v+1,k)};
const rest=p;for(p=0;p<at;)out.push(bit());o.forEach(x=>{pue(x[0]);pue(0);pue(0)});let end=r.length*8-1;while(!(r[end>>3]>>(7-(end&7))&1))end--;for(p=rest;p<=end;)out.push(bit());while(out.length&7)out.push(0);
const q=[];for(let i=0,z=0;i<out.length;i+=8){let v=0;for(let j=0;j<8;j++)v=v*2+out[i+j];if(z>=2&&v<=3){q.push(3);z=0}q.push(v);z=v?0:z+1}for(;e<b;e++)q.push(0);return q}
function patched(u){for(const [a,b] of nals(u))if((u[a]>>1&63)===33){const q=eager(u,a,b),r=new Uint8Array(u.length-(b-a)+q.length);r.set(u.subarray(0,a));r.set(q,a);r.set(u.subarray(b),a+q.length);return r}return u}
const isHevc=u=>{const x=nals(u)[0];return x&&[0x40,0x42,0x46].includes(u[x[0]])};
function gone(e){errs++;why=(''+e).slice(0,120);try{dec&&dec.close()}catch(e){}dec=null;wait=true;if(errs>3)postMessage({own:false});else if(tx)tx.sendKeyFrameRequest().catch(()=>{})}
function open(u,m){const hevc=isHevc(u),s=nals(u).find(x=>(u[x[0]]&31)===7),hex=v=>v.toString(16).padStart(2,'0'),c=hevc?'hev1.1.6.L153.B0':'avc1.'+(s?hex(u[s[0]+1])+hex(u[s[0]+2])+hex(u[s[0]+3]):'42e01f'),k=c+' '+(m.width||0)+'x'+(m.height||0);
if(dec&&k===kind)return;if(dec)try{dec.close()}catch(e){}kind=k;
dec=new VideoDecoder({output:f=>{if(ctx){if(cv.width!==f.displayWidth||cv.height!==f.displayHeight){cv.width=f.displayWidth;cv.height=f.displayHeight}ctx.drawImage(f,0,0)}f.close();if(!n.shown++)postMessage({own:true})},error:gone});
const g={codec:c,optimizeForLatency:true};if(m.width){g.codedWidth=m.width;g.codedHeight=m.height}if(!hevc)g.avc={format:'annexb'};dec.configure(g)}
const after=(a,b)=>(a-b)|0;
// Pictures go in one at a time, in order, evenly spaced: a late one moves the whole picture later rather than being thrown away.
function pump(){if(busy||!buf.length)return;const x=buf[0],now=performance.now();if(off===null){off=now+hold;first=x.t}const due=off+after(x.t,first)/90;if(due>now+4){busy=true;setTimeout(()=>{busy=false;pump()},Math.min(due-now,500));return}
if(now-due>20)off+=now-due-20;buf.shift();last=x.t;try{if(x.key)open(x.u,x.m);if(dec&&(x.key||!wait)){if(dec.decodeQueueSize>40){n.over++;wait=true}else{wait=false;dec.decode(new EncodedVideoChunk({type:x.key?'key':'delta',timestamp:n.fed*1000,data:x.u}));n.fed++}}}catch(e){gone(e)}pump()}
onmessage=e=>{if(e.data.canvas){cv=e.data.canvas;ctx=cv.getContext('2d',{alpha:false})}if(e.data.ask)postMessage({say:'own '+[mode,kind,about,'in '+n.fed,'shown '+n.shown,'late '+n.late,'over '+n.over,'errors '+errs+' '+why,'waiting '+buf.length+'+'+(dec?dec.decodeQueueSize:0)].join(' · ')})};
onrtctransform=e=>{const t=tx=e.transformer;mode=t.options.mode;t.readable.pipeThrough(new TransformStream({transform(f,c){try{const m=f.getMetadata(),key=f.type==='key';let u=new Uint8Array(f.data);if(key&&isHevc(u)){u=patched(u);if(mode!=='plain')f.data=u.slice().buffer}
if(mode==='own'&&/26[45]/.test(m.mimeType||'H264')){const x={t:(m.rtpTimestamp??f.timestamp)|0,key,m,u:u.slice()};if(last!==null&&after(x.t,last)<=0)n.late++;else{let i=buf.length;while(i&&after(buf[i-1].t,x.t)>0)i--;buf.splice(i,0,x);pump()}}}catch(e){errs++;why=''+e}c.enqueue(f)}})).pipeTo(t.writable).catch(()=>{})}</script><script>
const v=document.getElementById('v'),ms=new MediaStream(),late=[];let said=false;
const pc=new RTCPeerConnection({iceServers:['stun:stun.kinesisvideo.us-east-1.amazonaws.com:443','stun:stun.kinesisvideo.us-east-2.amazonaws.com:443','stun:stun.kinesisvideo.us-west-2.amazonaws.com:443','stun:stun.l.google.com:19302'].map(u=>({urls:u}))});
pc.addTransceiver('audio',{direction:'recvonly'});const vt=pc.addTransceiver('video',{direction:'recvonly'}),want='FORMAT',hold=HOLD;
try{if(want){const a=RTCRtpReceiver.getCapabilities('video').codecs,is=(x,n)=>x.mimeType.toLowerCase()==='video/'+n;if(a.some(x=>is(x,want)))vt.setCodecPreferences(a.filter(x=>[want,'rtx','red','ulpfec'].some(n=>is(x,n))))}}catch(e){}
try{if(hold)pc.getTransceivers().forEach(t=>t.receiver.jitterBufferTarget=hold)}catch(e){}
/* The TV's web engine drops any picture its decoder is slow to hand back, and this chip's always is: 9 a second lost, 7 shown. So we decode them ourselves (OWN is own, eager or plain). */
const o=document.getElementById('o'),own='OWN';let wk=null;
try{if(own!=='plain'&&window.RTCRtpScriptTransform){wk=new Worker(URL.createObjectURL(new Blob([document.getElementById('w').textContent],{type:'text/javascript'})));wk.onerror=e=>tv.stats('own failed: '+e.message);
wk.onmessage=e=>{const d=e.data;if(d.say)tv.stats(d.say);if('own' in d){o.style.visibility=d.own?'visible':'hidden';v.style.opacity=d.own?0:1}};
if(own==='own'){const c=o.transferControlToOffscreen();wk.postMessage({canvas:c},[c])}vt.receiver.transform=new RTCRtpScriptTransform(wk,{mode:own})}else if(own!=='plain')tv.stats('own: not on this TV')}catch(e){tv.stats('own failed: '+e)}
let was=null;async function look(){if(wk)wk.postMessage({ask:1});const r=[...(await pc.getStats()).values()],i=r.find(x=>x.type==='inbound-rtp'&&x.kind==='video');if(!i)return;
const p=r.find(x=>x.type==='candidate-pair'&&x.nominated)||{},c=r.find(x=>x.id===i.codecId)||{},lc=r.find(x=>x.id===p.localCandidateId)||{},rc=r.find(x=>x.id===p.remoteCandidateId)||{},o=was||{timestamp:i.timestamp-1e4,bytesReceived:0,packetsReceived:0,packetsLost:0,framesDecoded:0,qpSum:0},s=(i.timestamp-o.timestamp)/1000,g=i.packetsReceived-o.packetsReceived,l=i.packetsLost-o.packetsLost,f=i.framesDecoded-o.framesDecoded;was=i;
tv.stats([c.mimeType,c.sdpFmtpLine,i.frameWidth+'x'+i.frameHeight,Math.round((i.bytesReceived-o.bytesReceived)*8/s/1000)+' kbps',(f/s).toFixed(1)+' fps','lost '+l+' of '+(g+l),'resent '+(i.retransmittedPacketsReceived||0),'asked '+i.nackCount+'/'+i.pliCount,'dropped '+i.framesDropped,'freezes '+i.freezeCount+' '+(i.totalFreezesDuration||0).toFixed(1)+'s','quality '+(f&&i.qpSum?Math.round((i.qpSum-(o.qpSum||0))/f):'?'),'held '+Math.round(1000*i.jitterBufferDelay/Math.max(1,i.jitterBufferEmittedCount))+'ms','trip '+Math.round(1000*(p.currentRoundTripTime||0))+'ms',lc.candidateType+'>'+rc.candidateType+' '+lc.protocol,i.decoderImplementation].join(' · '))}
pc.ontrack=e=>{ms.addTrack(e.track);if(v.srcObject!==ms)v.srcObject=ms;v.play().catch(()=>{})};
pc.onicecandidate=e=>{if(e.candidate&&e.candidate.candidate)tv.ice(e.candidate.candidate,e.candidate.sdpMLineIndex||0)};
pc.onconnectionstatechange=()=>{if(pc.connectionState==='failed')tv.lost('failed')};
function shot(){if(!v.videoWidth)return;const c=document.createElement('canvas');c.width=Math.min(1280,v.videoWidth);c.height=Math.round(c.width*v.videoHeight/v.videoWidth);c.getContext('2d').drawImage(v,0,0,c.width,c.height);tv.picture(c.toDataURL('image/jpeg',.85))}
v.addEventListener('timeupdate',()=>{if(!said&&v.videoWidth){said=true;tv.playing(v.videoWidth,v.videoHeight);setTimeout(shot,1500);setTimeout(look,1e4);setTimeout(look,25e3);setInterval(shot,20000)}});
function fit(x){v.style.objectFit=x;o.style.objectFit=x}
function sound(on){v.muted=!on;v.play().catch(()=>{})}
function ice(c,i){const x={candidate:c,sdpMLineIndex:i};if(pc.remoteDescription)pc.addIceCandidate(x).catch(()=>{});else late.push(x)}
function answer(s){const at=s.indexOf('m=video');tv.stats('answer '+s.slice(at<0?0:at).split(/\r?\n/).filter(x=>/^(b=|a=(rtpmap|fmtp|rtcp-fb))/.test(x)).join(' | '));pc.setRemoteDescription({type:'answer',sdp:s}).then(()=>late.splice(0).forEach(x=>pc.addIceCandidate(x).catch(()=>{}))).catch(e=>tv.lost('answer '+e.name))}
pc.createOffer().then(o=>pc.setLocalDescription(o).then(()=>tv.offer(o.sdp))).catch(e=>tv.lost('offer '+e.name));
</script></body></html>"""
    }
}

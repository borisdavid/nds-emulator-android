package io.github.borisdavid.ndsemu
import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import io.github.borisdavid.ndsemu.net.*
class TmpDirectActivity : Activity() {
    private var s: LocalSession? = null
    private val h = Handler(Looper.getMainLooper())
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val l = object : NetSession.Listener {
            override fun onPlayers(session: NetSession, players: List<NetPlayer>) { Log.i("E2E", "players=${players.size} me=${session.myId}") }
            override fun onClosed(session: NetSession, reason: String) { Log.i("E2E", "closed: $reason") }
        }
        val code = intent.getStringExtra("code")!!
        Log.i("E2E", "supported=${DirectLink.isSupported(this)} missing=${DirectLink.missingPermissions(this)}")
        s = if (intent.getBooleanExtra("host", false)) LocalSession.hostDirect(this, code, "A", "Test", 0, l)
        else LocalSession.joinDirect(this, code, "B", "Test", 0, l)
        h.post(object : Runnable { override fun run() { Log.i("E2E", "label=${s?.label}"); h.postDelayed(this, 3000) } })
    }
    override fun onDestroy() { h.removeCallbacksAndMessages(null); s?.close(); super.onDestroy() }
}

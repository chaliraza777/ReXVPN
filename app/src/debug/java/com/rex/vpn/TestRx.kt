package com.rex.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/** Test branch only (debug build): the emulator script drives the VPN with it. */
class TestRx : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (i.getStringExtra("do")) {
            "add" -> {
                val id = i.getStringExtra("id")!!
                val link = String(java.util.Base64.getDecoder().decode(i.getStringExtra("b64")))
                Store.editProfiles(c) { l -> l.removeAll { it.id == id }; l.add(Profile(id, "default", link)) }
                Log.i("REX", "TEST added $id parsed=" + (Node.parse(link)?.label ?: "NO"))
            }
            "go" -> { Log.i("REX", "TEST prepare=" + android.net.VpnService.prepare(c.applicationContext)); Store.select(c, i.getStringExtra("id")!!); if (Core.state == Core.OFF) TunService.start(c) else TunService.switchTo(c) }
            "stop" -> TunService.stop(c)
            "set" -> { Store.setStr(c, i.getStringExtra("k")!!, i.getStringExtra("v")!!) }
        }
    }
}

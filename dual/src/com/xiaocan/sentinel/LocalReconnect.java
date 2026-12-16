package com.xiaocan.sentinel.dual;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;

/** Observe only while the user has started local polling. No platform requests here. */
final class LocalReconnect extends ConnectivityManager.NetworkCallback {
    private final ConnectivityManager manager;
    private final Runnable ready;
    private LocalReconnect(ConnectivityManager manager,Runnable ready) {
        this.manager=manager;
        this.ready=ready;
    }
    static LocalReconnect watch(Context context,Runnable ready) {
        try {
            ConnectivityManager manager=context.getSystemService(ConnectivityManager.class);
            if(manager==null)return null;
            LocalReconnect observer=new LocalReconnect(manager,ready);
            manager.registerDefaultNetworkCallback(observer);
            return observer;
        } catch(RuntimeException unavailable) { return null; }
    }
    @Override public void onCapabilitiesChanged(Network network,NetworkCapabilities caps) {
        if(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))ready.run();
    }
    boolean offline() {
        try {
            Network network=manager.getActiveNetwork();
            if(network==null)return true;
            NetworkCapabilities caps=manager.getNetworkCapabilities(network);
            // Some networks block Android's validation probe but still provide Internet.
            return caps!=null && (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    || caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL));
        } catch(RuntimeException unavailable) { return false; }
    }
    void close() {
        try { manager.unregisterNetworkCallback(this); } catch(RuntimeException ignored) {}
    }
}

package com.gonzalo.neolauncher;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Busca en el Wi-Fi los anuncios de «Depuración inalámbrica» (mDNS):
 * _adb-tls-pairing._tcp mientras la TV muestra el código, y _adb-tls-connect._tcp para conectarse.
 * El puerto cambia cada vez que se activa la depuración, por eso se busca en vez de guardarlo.
 */
final class Mdns {

    static final String PAIRING = "_adb-tls-pairing._tcp";
    static final String CONNECT = "_adb-tls-connect._tcp";

    /** Un servicio encontrado: nombre (adb-SERIE-xxxx), IP y puerto. */
    static final class Service {
        final String name, host;
        final int port;
        Service(String name, String host, int port) { this.name = name; this.host = host; this.port = port; }
    }

    private Mdns() { }

    /** Bloquea hasta ms milisegundos. Llamar desde un hilo de fondo. */
    @SuppressWarnings("deprecation")
    static List<Service> find(Context c, String type, long ms) {
        final NsdManager nsd = (NsdManager) c.getApplicationContext().getSystemService(Context.NSD_SERVICE);
        final List<NsdServiceInfo> seen = new ArrayList<NsdServiceInfo>();
        NsdManager.DiscoveryListener dl = new NsdManager.DiscoveryListener() {
            @Override public void onStartDiscoveryFailed(String t, int e) { }
            @Override public void onStopDiscoveryFailed(String t, int e) { }
            @Override public void onDiscoveryStarted(String t) { }
            @Override public void onDiscoveryStopped(String t) { }
            @Override public void onServiceFound(NsdServiceInfo s) { synchronized (seen) { seen.add(s); } }
            @Override public void onServiceLost(NsdServiceInfo s) { }
        };
        List<Service> out = new ArrayList<Service>();
        try {
            nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, dl);
        } catch (Exception e) {
            return out;
        }
        try {
            // se corta antes si ya apareció algo y pasó un rato prudente
            long end = System.currentTimeMillis() + ms;
            while (System.currentTimeMillis() < end) {
                Thread.sleep(150);
                synchronized (seen) { if (!seen.isEmpty() && System.currentTimeMillis() > end - ms / 2) break; }
            }
        } catch (InterruptedException ignored) { /* listo */ }
        try { nsd.stopServiceDiscovery(dl); } catch (Exception ignored) { /* ya parado */ }
        List<NsdServiceInfo> list;
        synchronized (seen) { list = new ArrayList<NsdServiceInfo>(seen); }
        for (NsdServiceInfo s : list) {
            Service r = resolve(nsd, s);
            if (r != null) out.add(r);
        }
        return out;
    }

    @SuppressWarnings("deprecation")
    private static Service resolve(NsdManager nsd, NsdServiceInfo s) {
        final NsdServiceInfo[] got = new NsdServiceInfo[1];
        final CountDownLatch done = new CountDownLatch(1);
        try {
            nsd.resolveService(s, new NsdManager.ResolveListener() {
                @Override public void onResolveFailed(NsdServiceInfo i, int e) { done.countDown(); }
                @Override public void onServiceResolved(NsdServiceInfo i) { got[0] = i; done.countDown(); }
            });
            done.await(3, TimeUnit.SECONDS);
        } catch (Exception e) {
            return null;
        }
        NsdServiceInfo i = got[0];
        if (i == null || i.getHost() == null || i.getPort() <= 0) return null;
        InetAddress a = i.getHost();
        return new Service(i.getServiceName(), a.getHostAddress(), i.getPort());
    }
}

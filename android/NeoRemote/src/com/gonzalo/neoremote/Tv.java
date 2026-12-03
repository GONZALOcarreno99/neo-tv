package com.gonzalo.neoremote;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.nio.file.Files;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Lo común para hablar con la TV: IP, llave ADB, Wake-on-LAN y un encendido rápido sin abrir la app. */
final class Tv {

    static final String DEFAULT_HOST = ""; // la primera vez la app busca la TV en la red
    private static KeyPair keyPair;

    private Tv() { }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("remote", Context.MODE_PRIVATE);
    }

    static String host(Context c) {
        return prefs(c).getString("host", DEFAULT_HOST);
    }

    /** 5555 con «Depuración por red»; con «Depuración inalámbrica», el que anuncia la TV (cambia seguido). */
    static int port(Context c) {
        return prefs(c).getInt("port", 5555);
    }

    // ---------- depuración inalámbrica (Android 11+, vincular con código) ----------

    /**
     * Vincula este celular con la TV usando el código de 6 cifras y deja guardado dónde conectarse.
     * where: "IP:puerto" que muestra la TV bajo el código, o vacío para buscarlo solo.
     * Devuelve un texto para mostrar.
     */
    static String pairWireless(Context c, String where, String code) throws Exception {
        if (!code.trim().matches("[0-9]{6}")) throw new Exception("El código son 6 números");
        String host = null;
        int pport = -1;
        where = where == null ? "" : where.trim();
        if (!where.isEmpty()) {
            int colon = where.lastIndexOf(':');
            if (colon <= 0) throw new Exception("Escribe IP y puerto así: 192.168.1.50:37123");
            host = where.substring(0, colon);
            pport = Integer.parseInt(where.substring(colon + 1).trim());
        } else {
            String known = host(c);
            for (Mdns.Service s : Mdns.find(c, Mdns.PAIRING, 6000)) {
                if (host == null || s.host.equals(known)) { host = s.host; pport = s.port; }
            }
            if (host == null) throw new Exception("No veo ninguna TV esperando código. En la TV deja abierta la ventana "
                    + "«Vincular dispositivo con código de vinculación» y vuelve a intentar, o escribe la IP y el puerto que muestra.");
        }
        KeyPair kp = keyPair(c);
        String guid = AdbTls.pair(host, pport, code, kp, Adb.publicKey((java.security.interfaces.RSAPublicKey) kp.getPublic()));
        prefs(c).edit().putBoolean("wireless", true).putString("guid", guid).putString("host", host)
                .remove("mac").remove("serial").apply();
        // ahora el puerto para conectarse (es otro que el de vincular)
        Mdns.Service svc = findConnect(c, host, guid);
        if (svc == null) return "Vinculado. Ahora en ⚙ escribe la IP y el puerto que dice la TV en «Depuración inalámbrica» "
                + "(arriba, «Dirección IP y puerto»).";
        Adb a = Adb.connect(svc.host, svc.port, 3000, kp, null, false);
        try {
            String serial = a.exec("getprop ro.serialno", 3000).trim();
            prefs(c).edit().putString("host", svc.host).putInt("port", svc.port).putString("serial", serial).apply();
        } finally {
            a.close();
        }
        return "¡Listo! TV vinculada";
    }

    /** El anuncio _adb-tls-connect de la TV vinculada (mismo nombre que dio al vincular, o la misma IP). */
    static Mdns.Service findConnect(Context c, String host, String guid) {
        Mdns.Service byHost = null;
        for (Mdns.Service s : Mdns.find(c, Mdns.CONNECT, 5000)) {
            if (guid != null && !guid.isEmpty() && s.name.equals(guid)) return s;
            if (s.host.equals(host)) byHost = s;
        }
        return byHost;
    }

    /** Si la TV usa depuración inalámbrica y el puerto cambió (se reinició), lo vuelve a encontrar. */
    static boolean reviveWireless(Context c) {
        SharedPreferences p = prefs(c);
        if (!p.getBoolean("wireless", false)) return false;
        Mdns.Service s = findConnect(c, host(c), p.getString("guid", null));
        if (s == null) return false;
        if (s.host.equals(host(c)) && s.port == port(c)) return false;
        p.edit().putString("host", s.host).putInt("port", s.port).apply();
        return true;
    }

    static synchronized KeyPair keyPair(Context c) throws Exception {
        if (keyPair != null) return keyPair;
        File priv = new File(c.getFilesDir(), "adbkey"), pub = new File(c.getFilesDir(), "adbkey.pub");
        KeyFactory kf = KeyFactory.getInstance("RSA");
        if (priv.exists() && pub.exists()) {
            PrivateKey pk = kf.generatePrivate(new PKCS8EncodedKeySpec(Files.readAllBytes(priv.toPath())));
            PublicKey pu = kf.generatePublic(new X509EncodedKeySpec(Files.readAllBytes(pub.toPath())));
            return keyPair = new KeyPair(pu, pk);
        }
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        keyPair = g.generateKeyPair();
        try (FileOutputStream o = new FileOutputStream(priv)) { o.write(keyPair.getPrivate().getEncoded()); }
        try (FileOutputStream o = new FileOutputStream(pub)) { o.write(keyPair.getPublic().getEncoded()); }
        return keyPair;
    }

    /** Paquete mágico Wake-on-LAN (la TV tiene WoL y WoW activados). */
    static void wakeOnLan(Context c) {
        String mac = prefs(c).getString("mac", null);
        if (mac == null) return;
        try {
            String[] parts = mac.split(":");
            byte[] m = new byte[6];
            for (int i = 0; i < 6; i++) m[i] = (byte) Integer.parseInt(parts[i], 16);
            byte[] pkt = new byte[102];
            for (int i = 0; i < 6; i++) pkt[i] = (byte) 0xFF;
            for (int i = 6; i < pkt.length; i++) pkt[i] = m[(i - 6) % 6];
            String h = host(c);
            if (h.isEmpty()) return;
            String bcast = h.substring(0, h.lastIndexOf('.')) + ".255";
            try (DatagramSocket s = new DatagramSocket()) {
                s.setBroadcast(true);
                for (String target : new String[] { "255.255.255.255", bcast, h })
                    s.send(new DatagramPacket(pkt, pkt.length, InetAddress.getByName(target), 9));
            }
        } catch (Exception ignored) { /* best effort */ }
    }

    /**
     * Las IP a revisar: las de la red Wi-Fi (o cable) del celular. Antes se tomaba la última
     * interfaz con IPv4, que en muchos celulares es la de datos móviles o la de una VPN, y
     * entonces se buscaba la TV en una red donde no está.
     */
    static List<String> lanHosts(Context c) {
        List<String> hosts = new ArrayList<String>();
        int[] net = wifiAddress(c);
        if (net == null) net = ifaceAddress();
        if (net == null) return hosts;
        int ip = net[0], len = Math.max(22, Math.min(30, net[1])); // como mucho 1022 equipos
        int mask = len == 0 ? 0 : -1 << (32 - len);
        int base = ip & mask, count = (1 << (32 - len)) - 2;
        for (int i = 1; i <= count; i++) {
            int h = base + i;
            if (h == ip) continue;
            hosts.add(((h >>> 24) & 255) + "." + ((h >>> 16) & 255) + "." + ((h >>> 8) & 255) + "." + (h & 255));
        }
        return hosts;
    }

    /** {ip, largo del prefijo} de la red Wi-Fi o Ethernet, según Android. */
    @SuppressWarnings("deprecation")
    private static int[] wifiAddress(Context c) {
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            for (android.net.Network n : cm.getAllNetworks()) {
                android.net.NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                if (nc == null || !(nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
                        || nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET))) continue;
                android.net.LinkProperties lp = cm.getLinkProperties(n);
                if (lp == null) continue;
                for (android.net.LinkAddress la : lp.getLinkAddresses())
                    if (la.getAddress() instanceof Inet4Address)
                        return new int[] { toInt(la.getAddress()), la.getPrefixLength() };
            }
        } catch (Exception ignored) { /* se prueba con las interfaces */ }
        return null;
    }

    /** Respaldo: la interfaz wlan/eth, nunca datos móviles (rmnet, ccmni...) ni VPN (tun). */
    private static int[] ifaceAddress() {
        try {
            for (Enumeration<NetworkInterface> e = NetworkInterface.getNetworkInterfaces(); e.hasMoreElements(); ) {
                NetworkInterface ni = e.nextElement();
                String name = ni.getName() == null ? "" : ni.getName();
                if (!(name.startsWith("wlan") || name.startsWith("eth") || name.startsWith("ap"))) continue;
                for (java.net.InterfaceAddress ia : ni.getInterfaceAddresses())
                    if (ia.getAddress() instanceof Inet4Address && !ia.getAddress().isLoopbackAddress())
                        return new int[] { toInt(ia.getAddress()), ia.getNetworkPrefixLength() };
            }
        } catch (Exception ignored) { /* sin red */ }
        return null;
    }

    private static int toInt(InetAddress a) {
        byte[] b = a.getAddress();
        return ((b[0] & 255) << 24) | ((b[1] & 255) << 16) | ((b[2] & 255) << 8) | (b[3] & 255);
    }

    /** Equipos de la red local con el puerto 5555 (ADB) abierto. */
    static List<String> openPorts(Context c) {
        final List<String> found = Collections.synchronizedList(new ArrayList<String>());
        List<String> hosts = lanHosts(c);
        if (hosts.isEmpty()) return found;
        ExecutorService ex = Executors.newFixedThreadPool(64);
        for (final String ip : hosts) {
            ex.execute(() -> {
                try (Socket s = new Socket()) {
                    s.connect(new InetSocketAddress(ip, 5555), 400);
                    found.add(ip);
                } catch (IOException ignored) { /* no es la TV */ }
            });
        }
        ex.shutdown();
        try { ex.awaitTermination(25, TimeUnit.SECONDS); } catch (InterruptedException ignored) { /* listo */ }
        ex.shutdownNow();
        return new ArrayList<String>(found);
    }

    /** true si el celular está en un Wi-Fi (o cable); si no, buscar la TV no tiene sentido. */
    static boolean onLan(Context c) {
        return wifiAddress(c) != null || ifaceAddress() != null;
    }

    /**
     * Busca la TV si cambió de IP (el router le dio otra). Solo acepta un equipo que ya autorizó
     * esta llave y, si se conoce, con el mismo número de serie. Guarda la IP nueva y la devuelve.
     */
    static String find(Context c, List<String> candidates) {
        String serial = prefs(c).getString("serial", null);
        for (String ip : candidates) {
            Adb a = null;
            try {
                a = Adb.connect(ip, 5555, 800, keyPair(c), null, false);
                String s = a.exec("getprop ro.serialno", 3000).trim();
                if (serial == null || serial.equals(s)) {
                    prefs(c).edit().putString("host", ip).putInt("port", 5555).putString("serial", s).apply();
                    return ip;
                }
            } catch (Exception ignored) { /* otro equipo o sin autorizar */
            } finally {
                if (a != null) a.close();
            }
        }
        return null;
    }

    /** Conexión corta; si la TV no contesta, la despierta por la red y reintenta unos segundos. */
    private static Adb connect(Context c, boolean wake) throws Exception {
        long end = System.currentTimeMillis() + (wake ? 12000 : 1500);
        int tries = 0;
        boolean searched = false;
        while (true) {
            try {
                return Adb.connect(host(c), port(c), 1200, keyPair(c), null);
            } catch (Exception e) {
                // a mitad de la espera, si sigue sin contestar, ver si la TV cambió de IP
                if (wake && !searched && System.currentTimeMillis() > end - 6000) {
                    searched = true;
                    if (find(c, openPorts(c)) != null) continue;
                }
                if (System.currentTimeMillis() > end) throw e;
                if (wake && tries++ % 3 == 0) wakeOnLan(c);
                Thread.sleep(300);
            }
        }
    }

    /** true = encendida, false = en reposo, null = no se pudo conectar. */
    static Boolean state(Context c) {
        Adb a = null;
        try {
            a = connect(c, false);
            return a.exec("dumpsys power | grep -m1 -o 'mWakefulness=[A-Za-z]*'", 3000).contains("Awake");
        } catch (Exception e) {
            return null;
        } finally {
            if (a != null) a.close();
        }
    }

    /** Prende si está apagada y apaga si está prendida. Devuelve el estado final (null si no responde). */
    static Boolean toggle(Context c) {
        Adb a = null;
        try {
            wakeOnLan(c); // por si la TV apagó la red; a una TV prendida no le hace nada
            a = connect(c, true);
            // prender con la pantalla de NEO (~0,1 s); si NEO no está, con input keyevent
            String o = a.exec("if dumpsys power | grep -q 'mWakefulness=Awake'; then input keyevent 223; echo apagada; "
                    + "else cmd activity start-activity -n com.gonzalo.neolauncher/.WakeActivity >/dev/null 2>&1 "
                    + "|| input keyevent 224; echo encendida; fi", 6000);
            return o.contains("encendida");
        } catch (Exception e) {
            return null;
        } finally {
            if (a != null) a.close();
        }
    }
}

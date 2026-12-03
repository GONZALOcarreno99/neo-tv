package com.gonzalo.neolauncher;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;

/**
 * Dibuja la flecha del puntero de NEO Remote encima de todo.
 * El ayudante de teclas (KeyServer) le manda "x y" por 127.0.0.1:47800 cada vez que el puntero se mueve.
 * La capa transparente solo existe mientras el puntero está a la vista (6 s después del último movimiento se quita).
 */
public class CursorService extends Service {

    private static final int PORT = 47800;
    private static final long HIDE_AFTER_MS = 6000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private View arrow;
    /** Capa transparente a pantalla completa; solo existe mientras se ve el puntero. */
    private android.widget.FrameLayout layer;
    private boolean shown;
    private WindowManager.LayoutParams lp;
    private int half;
    private float tx, ty, cx, cy;
    private boolean framePending;
    private ServerSocket server;
    private volatile boolean running = true;

    private final Runnable hide = new Runnable() {
        @Override public void run() { detach(); }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel("cursor", "Puntero", NotificationManager.IMPORTANCE_MIN));
        startForeground(1, new Notification.Builder(this, "cursor")
                .setContentTitle("Puntero de NEO Remote")
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .build());

        float d = getResources().getDisplayMetrics().density;
        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        arrow = new PointerView(this);
        half = Math.round(23 * d);
        layer = new android.widget.FrameLayout(this);
        layer.addView(arrow, new android.widget.FrameLayout.LayoutParams(half * 2, half * 2, Gravity.TOP | Gravity.START));
        lp = new WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.flags |= WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED; // la ventana de un servicio no lo trae por defecto
        try {
            wm.addView(layer, lp); // prueba el permiso de superposición
            shown = true;
            detach();
        } catch (Exception e) {
            // sin permiso de superposición no hay flecha
            stopSelf();
            return;
        }
        new Thread(this::serve, "cursor-server").start();
    }

    @Override
    public int onStartCommand(Intent i, int flags, int id) {
        return START_STICKY;
    }

    private void serve() {
        try {
            server = new ServerSocket(PORT, 4, InetAddress.getByName("127.0.0.1"));
            while (running) {
                final Socket s = server.accept();
                new Thread(() -> read(s), "cursor-client").start();
            }
        } catch (Exception e) {
            android.util.Log.w("NeoCursor", "servidor del puntero detenido", e);
        }
    }

    private void read(Socket s) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"))) {
            String l;
            while ((l = r.readLine()) != null) {
                final String line = l;
                final long arrival = SystemClock.uptimeMillis(); // al llegar, no cuando el hilo principal se desocupa
                handler.post(() -> apply(line, arrival));
            }
        } catch (Exception ignored) { /* el ayudante se desconectó */ }
    }

    private void apply(String line, long arrival) {
        handler.removeCallbacks(hide);
        if (line.equals("h")) {
            detach();
            return;
        }
        if (line.equals("c")) {
            // clic: el punto se encoge y vuelve
            arrow.animate().cancel();
            arrow.setScaleX(0.6f);
            arrow.setScaleY(0.6f);
            arrow.animate().scaleX(1f).scaleY(1f).setDuration(220).start();
            handler.postDelayed(hide, HIDE_AFTER_MS);
            return;
        }
        String[] p = line.split(" ");
        if (p.length < 2) return;
        tx = Integer.parseInt(p[0]) - half; // el centro del punto es la posición
        ty = Integer.parseInt(p[1]) - half;
        if (p.length >= 3) {
            try {
                addSample(Long.parseLong(p[2]), tx, ty, arrival);
            } catch (NumberFormatException ignored) { /* sin hora: modo simple */ }
        }
        if (!shown) {
            cx = tx; // aparece directo donde está, sin deslizarse desde la posición vieja
            cy = ty;
            place();
            attach();
        } else if (!framePending) {
            framePending = true;
            Choreographer.getInstance().postFrameCallback(frame);
        }
        handler.postDelayed(hide, HIDE_AFTER_MS);
    }

    /**
     * Las posiciones llegan por Wi-Fi a saltos (varias juntas y luego ninguna). En vez de mover la
     * ventana con cada una, se mueve una vez por cuadro y acercándose al destino, así se ve fluido.
     */
    private final Choreographer.FrameCallback frame = new Choreographer.FrameCallback() {
        @Override public void doFrame(long nanos) {
            framePending = false;
            if (count > 0 && SystemClock.uptimeMillis() - lastArrival < 1000) {
                if (interpolate(nanos / 1000000)) {
                    framePending = true;
                    Choreographer.getInstance().postFrameCallback(this);
                }
                place();
                return;
            }
            cx += (tx - cx) * 0.65f;
            cy += (ty - cy) * 0.65f;
            if (Math.abs(tx - cx) < 0.5f && Math.abs(ty - cy) < 0.5f) {
                cx = tx;
                cy = ty;
            } else {
                framePending = true;
                Choreographer.getInstance().postFrameCallback(this);
            }
            place();
        }
    };

    // ---------- reproducción con hora (como en los juegos en red) ----------
    // El celular pone su hora en cada movimiento. La TV los dibuja con un pequeño retraso, repartidos
    // según esa hora, así una ráfaga de 6 movimientos juntos se ve como 6 cuadros parejos.

    private static final int CAP = 64;
    private final long[] st = new long[CAP];
    private final float[] sx = new float[CAP], sy = new float[CAP];
    private int head, count;
    private long offset = Long.MAX_VALUE, offsetAt, lastArrival;
    private float delay = 40;        // ms de margen; se ajusta solo a lo que tiembla el Wi-Fi
    private float lateMax;
    private long lateWindowAt;

    private void addSample(long senderMs, float x, float y, long arrival) {
        if (count > 0) {
            long prevT = st[(head + count - 1) % CAP];
            if (senderMs < prevT) { count = 0; offset = Long.MAX_VALUE; }          // el celular se reinició
            else if (senderMs - prevT > 120) push(senderMs - 17, sx[(head + count - 1) % CAP], sy[(head + count - 1) % CAP]); // estaba quieto: no deslizar durante la pausa
        }
        // la diferencia mínima entre llegar y enviar es el reloj del celular visto desde la TV (sin retraso de red)
        long d = arrival - senderMs;
        // sube muy despacio (0,5 ms por segundo) por si los relojes se separan; nunca a saltos
        if (offset == Long.MAX_VALUE) offset = d;
        else offset = Math.min(d, offset + (arrival - offsetAt) / 2000);
        offsetAt = arrival;
        // cuánto llega tarde este movimiento respecto del más rápido: de ahí sale el margen
        float late = d - offset;
        if (arrival - lateWindowAt > 1500) { delay = Math.max(16, Math.min(110, lateMax + 12)); lateMax = 0; lateWindowAt = arrival; }
        if (late > lateMax) lateMax = late;
        if (late + 12 > delay) delay = Math.min(110, late + 12);                     // subir enseguida, bajar despacio
        lastArrival = arrival;
        push(senderMs, x, y);
    }

    private void push(long t, float x, float y) {
        if (count == CAP) { head = (head + 1) % CAP; count--; }
        int i = (head + count) % CAP;
        st[i] = t; sx[i] = x; sy[i] = y;
        count++;
    }

    /** Pone cx, cy en la posición que tocaba hace «delay» ms. Devuelve true si todavía falta recorrido. */
    private boolean interpolate(long nowMs) {
        double t = nowMs - offset - delay;
        // descartar lo que ya pasó (dejando una muestra antes de t)
        while (count > 1 && st[(head + 1) % CAP] <= t) { head = (head + 1) % CAP; count--; }
        int a = head;
        if (count == 1 || t <= st[a]) {
            cx = sx[a]; cy = sy[a];
            return count > 1 || t < st[a];
        }
        int b = (head + 1) % CAP;
        float k = (float) ((t - st[a]) / Math.max(1, st[b] - st[a]));
        cx = sx[a] + (sx[b] - sx[a]) * k;
        cy = sy[a] + (sy[b] - sy[a]) * k;
        return true;
    }

    /**
     * El punto se desliza dentro de la capa (solo cambia su posición de dibujo, lo hace el hilo de
     * render). Mover una ventana chica en cada cuadro le cuesta mucho más a la TV.
     */
    private void place() {
        arrow.setTranslationX(cx);
        arrow.setTranslationY(cy);
    }

    private void attach() {
        if (shown) return;
        try {
            wm.addView(layer, lp);
            shown = true;
        } catch (Exception ignored) { /* sin permiso */ }
    }

    /** Sin puntero no queda ninguna capa encima del video. */
    private void detach() {
        if (!shown) return;
        shown = false;
        try { wm.removeViewImmediate(layer); } catch (Exception ignored) { /* ya no estaba */ }
    }

    @Override
    public void onDestroy() {
        running = false;
        try { if (server != null) server.close(); } catch (Exception ignored) { /* ya cerrado */ }
        detach();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    /** Puntero estilo TV: punto blanco con halo suave y anillo, legible sobre fondos claros y oscuros. */
    private static final class PointerView extends View {
        private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint shade = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float d;

        PointerView(Context c) {
            super(c);
            d = c.getResources().getDisplayMetrics().density;
            shade.setColor(0x59000000);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(2.5f * d);
            ring.setColor(0xF2FFFFFF);
            dot.setColor(0xFFFFFFFF);
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            glow.setShader(new RadialGradient(w / 2f, h / 2f, w / 2f,
                    new int[] { 0x66FFFFFF, 0x2622D3EE, 0x00000000 }, new float[] { 0.35f, 0.7f, 1f },
                    Shader.TileMode.CLAMP));
        }

        @Override
        protected void onDraw(Canvas c) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            c.drawCircle(cx, cy, cx, glow);
            c.drawCircle(cx, cy, 12 * d, shade);
            c.drawCircle(cx, cy, 11 * d, ring);
            c.drawCircle(cx, cy, 5.5f * d, dot);
        }
    }
}

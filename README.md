# NEO TV

Optimiza tu Android TV / Google TV desde el celular, **sin root y sin borrar nada de forma permanente**. Y si quieres, cámbiale la pantalla de inicio por una más limpia y contrólala desde el celular.

Lo hice para mi TV JVC (Android TV 11, 1,3 GB de RAM) que iba lentísima. Con la optimización, en mi TV:

| | Antes | Después |
|---|---|---|
| Volver al inicio | 0,55 s | 0,20 s |
| RAM libre | 549 MB | 625 MB |

Abrir apps como YouTube o Netflix casi no cambió (5-10 %). Lo que más se nota es al moverse por los menús y al volver al inicio. Cada TV es distinta: tus números pueden ser otros.

## Qué hay aquí

| Carpeta | Qué es |
|---|---|
| [`optimizer/`](optimizer) | El optimizador. Corre dentro de la TV y todo lo que hace se puede deshacer |
| [`android/NeoRemote`](android/NeoRemote) | App para el celular o tablet Android: control remoto (puntero, voz, teclado) + **Optimizar TV** |
| [`android/NeoLauncher`](android/NeoLauncher) | NEO, pantalla de inicio para la TV + control web para iPhone (con pestaña **Limpiar**) |
| [`pc/`](pc) | NEO PC: prender, apagar y suspender tu PC con Windows desde la TV, la tablet o el iPhone |
| [`ios/`](ios) | App de iPhone empezada, sin probar (necesita una Mac) |

## Qué hace el optimizador

1. **Desactiva apps que la TV no necesita**. No las borra: quedan en la TV, apagadas.
2. **Acelera las animaciones** (de 1.0 a 0.5).
3. **Limpia la caché** de las apps. No toca tus cuentas ni tus datos.

Apps que puede desactivar (solo aparecen las que tu TV tiene):

| App | Por defecto |
|---|---|
| Rastreador ACR (`tv.anoki.acr.controller`): mira lo que ves para mostrarte publicidad | ✅ |
| Reportes de errores a Google | ✅ |
| Modo demostración de tienda | ✅ |
| Servicio de impresoras | ✅ |
| Google Play Juegos | ✅ |
| Protector de pantalla básico | ✅ |
| Prime Video, YouTube Music, Google Play Películas, canales gratis con publicidad | tú eliges |
| TalkBack (lector de pantalla) | tú eliges. No lo quites si alguien en casa lo usa |

Nunca toca la Play Store, los servicios de Google, los ajustes, el Wi-Fi, el Bluetooth, el sintonizador/HDMI ni la pantalla de inicio que estés usando.

**Para deshacer:** botón **Deshacer todo** en cualquiera de las apps, o `optimizar-pc --revertir`. Vuelve a activar exactamente lo que desactivó NEO y deja las animaciones como estaban.

## Antes de empezar (una sola vez)

1. En la TV: **Ajustes › Sistema › Acerca de** y pulsa **Compilación** 7 veces. Aparece "Ahora eres desarrollador".
2. **Ajustes › Sistema › Opciones de desarrollador** y activa **Depuración USB** y **Depuración por red** (en algunas marcas se llama "ADB por red"). Si tu TV no tiene «Depuración por red» pero sí **«Depuración inalámbrica»** (la que pide un código de vinculación), mira [Depuración inalámbrica](#depuración-inalámbrica-google-tv-android-11).
3. Anota la IP de la TV: **Ajustes › Red e Internet ›** tu Wi-Fi.
4. La primera vez que te conectes, la TV muestra un aviso: marca **Permitir siempre** y acepta.

## ¿No conecta? Revisa esto en orden

| Lo que ves | Qué pasa | Qué hacer |
|---|---|---|
| La app dice **«No encontré la TV»** | La TV no tiene abierta la depuración por red, o están en Wi-Fi distintos | Activa **Depuración por red** (pasos de arriba). TV y celular en el **mismo Wi-Fi**: no la red de invitados. Apaga la VPN del celular. Si sigue igual: ⚙ › escribe la IP de la TV a mano |
| En la TV no aparece **«Depuración por red»**, solo **«Depuración inalámbrica»** (pide un código de vinculación) | Pasa en varias Google TV y TVs con Android 11 o más nuevo | Vincula con el código: mira [Depuración inalámbrica](#depuración-inalámbrica-google-tv-android-11) |
| Apareció un aviso en la TV y se fue | Era **«¿Permitir depuración?»** y se cerró solo | Vuelve a tocar un botón y, en la TV, marca **Permitir siempre** y toca **Aceptar** con el control de la TV |
| En el iPhone: **«Reconectando…»** o los botones no hacen nada | La versión 1.0 se trababa si la TV todavía no había dado el permiso | Instala la versión 1.1 o más nueva. Ahora la página dice arriba, en amarillo, qué falta hacer en la TV |
| La página `http://IP:8686` no abre | NEO no está corriendo | Abre NEO una vez en la TV. La IP es la de la TV (**Ajustes › Red**), no la del celular |
| El código de 6 cifras desaparece muy rápido | La TV no deja a NEO dibujar encima de otras apps | Desde la 1.1 el código se repite en pantalla mientras sirve (1 minuto) |
| Funcionaba y, después de apagar la TV, dejó de conectar | Algunas marcas apagan la depuración por red al reiniciar | Vuelve a activarla en Opciones de desarrollador |

## Depuración inalámbrica (Google TV, Android 11+)

Algunas TVs no tienen «Depuración por red»: solo **«Depuración inalámbrica»**, que se vincula con un código de 6 cifras. Desde la versión 1.3 funciona también en Android 11:

1. En la TV: **Opciones de desarrollador › Depuración inalámbrica**, actívala y entra. Elige **Vincular dispositivo con código de vinculación** y deja esa ventana abierta.
2. **Celular Android:** NeoRemote › ⚙ › **Vincular con código**. Escribe el código (la TV se busca sola; si no aparece, escribe también la IP y el puerto que salen debajo del código).
3. **iPhone:** abre `http://IP-DE-TU-TV:8686`. Arriba, en el aviso amarillo, escribe el código (y si hace falta, el puerto) y toca **Vincular**.

Se vincula una sola vez. Si la TV se reinicia, el puerto cambia y NEO lo vuelve a encontrar solo, mientras la depuración inalámbrica siga activada.

Funciona en Android 11 o más nuevo, tanto en el celular como en la TV. Si la depuración inalámbrica se apaga (algunas TVs la apagan al cambiar de Wi-Fi), vuelve a activarla: no hace falta vincular de nuevo.

## Opción 1 · Celular Android

1. Descarga `NeoRemote.apk` de [Releases](../../releases/latest) e instálalo (Android te pedirá permitir apps de fuentes desconocidas).
2. Ábrelo con el celular en el mismo Wi-Fi que la TV. Busca la TV solo.
3. Acepta el aviso en la TV.
4. Toca el engranaje ⚙ › **Optimizar TV**, revisa la lista y toca **Optimizar**.

## Opción 2 · iPhone

En iPhone no hay app todavía: se usa el control web de NEO, que corre en la propia TV.

1. Instala NEO en la TV sin PC: desde la Play Store de la TV instala **Downloader**, ábrelo y escribe
   `https://github.com/GONZALOcarreno99/neo-tv/releases/latest/download/NeoLauncher.apk`
2. Abre NEO en la TV y acepta el aviso de depuración (**Permitir siempre**).
3. En el iPhone, abre Safari en `http://IP-DE-TU-TV:8686` y escribe el código que aparece en la TV.
4. Pestaña **Limpiar** › marca las apps › **Optimizar**.

Consejo: en Safari toca Compartir › **Agregar a pantalla de inicio** y queda como una app.

## Actualizaciones

Desde la versión 1.4 todo se actualiza desde las Releases de este repo:

- **TV (NEO):** revisa cada 12 horas y se instala sola, sin preguntar, cuando la TV está en reposo o se está usando otra app.
- **iPhone:** no hay nada que actualizar: la página la entrega NEO desde la TV.
- **Celular o tablet Android (NeoRemote):** al abrirla avisa si hay versión nueva y se instala con un toque (Android pide confirmar la primera vez). También en ⚙ › **Buscar actualizaciones**.

Android solo acepta la actualización si viene firmada con la misma llave que la versión instalada.

## Opción 3 · PC (Windows, Mac o Linux)

Necesitas `adb` ([Platform Tools](https://developer.android.com/tools/releases/platform-tools)).

```powershell
# Windows
powershell -ExecutionPolicy Bypass -File optimizer\optimizar-pc.ps1 -Ip 192.168.1.50
powershell -ExecutionPolicy Bypass -File optimizer\optimizar-pc.ps1 -Ip 192.168.1.50 -Revertir
```

```bash
# Mac / Linux
./optimizer/optimizar-pc.sh 192.168.1.50
./optimizer/optimizar-pc.sh 192.168.1.50 --revertir
```

O directo, sin los scripts:

```bash
adb connect 192.168.1.50:5555
adb push optimizer/optimizar.sh /data/local/tmp/
adb shell sh /data/local/tmp/optimizar.sh lista
adb shell sh /data/local/tmp/optimizar.sh aplicar      # las recomendadas
adb shell sh /data/local/tmp/optimizar.sh revertir
```

## Control de la PC (Windows)

NEO puede **prender** la PC (Wake-on-LAN: la TV o la tablet mandan un Magic Packet) y **apagarla o suspenderla** (con un pequeño agente que corre en la PC). Aparece en la tarjeta **Mi PC** del control web, en la tablet y en Siri (`do=pc_on`, `pc_off`, `pc_sleep`).

1. En la PC instala Android Platform Tools (`winget install Google.PlatformTools`) y conéctate una vez a la TV con `adb connect IP_DE_LA_TV:5555` (en la TV elige «Permitir siempre»).
2. Doble clic en `pc\Instalar control de la PC.bat` y acepta el permiso de administrador. La primera vez pide la IP de la TV.
3. El instalador copia los scripts a `C:\ProgramData\NeoPC`, crea una cuenta local **NeoPC** sin permisos de administrador (solo puede apagar/suspender y no puede iniciar sesión), abre el puerto 8687 solo para la red local, crea la tarea **NEO PC** al iniciar Windows y le pasa a la TV la MAC, la IP y una clave aleatoria. NEO guarda la clave en su almacenamiento privado; la tablet recibe una copia sin clave.

**Para que prenda estando apagada:** la PC tiene que estar conectada por cable de red, y en el BIOS hay que desactivar **ErP** y activar **Power On By PCI-E** (o «Wake on LAN», según la placa). En Windows, en las propiedades de la tarjeta de red, deja activado **Activar con Magic Packet** y desactiva **Activar al coincidir el patrón**; si no, la PC se despierta sola al rato de suspenderla.

**Para quitarlo:** como administrador, `powershell -ExecutionPolicy Bypass -File C:\ProgramData\NeoPC\desinstalar.ps1`.

## Compilar las apps

No usan Gradle ni Android Studio, solo las herramientas del SDK. En Windows:

- Android SDK con `build-tools/35.0.0` y `platforms/android-34` (o la variable `ANDROID_HOME`)
- JDK 17 o más nuevo (`javac` y `keytool` en el PATH)

```powershell
android\NeoRemote\build.ps1      # primero: genera el ayudante que también usa NEO
android\NeoLauncher\build.ps1
```

La primera vez se crea `debug.keystore` para firmar. Es tuyo: no lo subas.

## Seguridad

La depuración por red le da control total de la TV a cualquier equipo que **tú** autorices. Por eso:

- **Acepta el aviso «Permitir depuración» solo cuando lo pediste tú.** Si aparece de la nada, alguien en tu Wi-Fi está intentando entrar: toca **Cancelar**.
- Úsalo solo en el Wi-Fi de tu casa, con contraseña (WPA2 o WPA3). No en redes públicas ni compartidas.
- Para quitar todos los permisos dados: **Opciones de desarrollador › Revocar autorizaciones de depuración**. Si ya no lo usas, apaga **Depuración por red**.
- El control web de NEO funciona por HTTP en tu red local (sin cifrar). Para entrar pide un código de 6 cifras que solo aparece en la pantalla de la TV; tras 5 intentos fallidos se bloquea, cada vez por más tiempo. Para desemparejar todos los celulares: Opciones de NEO › **Olvidar celulares**.
- El optimizador solo toca apps de su lista, guarda su registro en una carpeta donde las apps de la TV no pueden escribir y al deshacer revisa cada línea antes de usarla.
- Comprueba que el APK que bajas es el publicado: cada Release trae su SHA-256.

¿Encontraste un problema de seguridad? Abre un issue sin detalles de cómo explotarlo y te contacto.

## Aviso

Lo probé en mi TV (JVC con Android TV 11, chip MediaTek). Debería funcionar en la mayoría de Android TV y Google TV, pero cada marca cambia cosas. Úsalo bajo tu responsabilidad y, si algo se ve raro, usa **Deshacer todo**.

## Licencia

MIT

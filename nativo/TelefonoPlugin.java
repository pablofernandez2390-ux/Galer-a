package uy.migaleria.app;

import android.Manifest;
import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.net.Uri;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.util.Base64;
import android.util.Size;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Lo que la galería necesita de Android:
 * huella, carpetas de imágenes del teléfono, guardar archivos y recibir lo que otras apps comparten.
 * Solo lee imágenes y videos; nunca borra ni modifica los que ya están en el teléfono.
 */
@CapacitorPlugin(
    name = "Telefono",
    permissions = {
        @Permission(alias = "viejo", strings = { Manifest.permission.READ_EXTERNAL_STORAGE }),
        @Permission(alias = "medios", strings = { "android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VIDEO" }),
        @Permission(alias = "elegidos", strings = {
            "android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VIDEO", "android.permission.READ_MEDIA_VISUAL_USER_SELECTED"
        })
    }
)
public class TelefonoPlugin extends Plugin {

    private static final int PARTE = 900000;   // múltiplo de 3, para que cada parte en base64 quede completa
    private final ExecutorService fondo = Executors.newFixedThreadPool(3);

    private Uri destino = null;
    private OutputStream salida = null;
    private InputStream entrada = null;
    private String textoRecibido = null;
    private final List<Uri> recibidos = new ArrayList<>();

    private ContentResolver cr() {
        return getContext().getContentResolver();
    }

    @Override
    public void load() {
        if (getActivity() != null) anotar(getActivity().getIntent());
    }

    /* ---------- Permiso para ver las fotos ---------- */

    private boolean tiene(String permiso) {
        return getContext().checkSelfPermission(permiso) == PackageManager.PERMISSION_GRANTED;
    }

    /** "total", "parcial" (solo las que elegiste) o "no" */
    private String estadoPermiso() {
        if (Build.VERSION.SDK_INT < 33) return tiene(Manifest.permission.READ_EXTERNAL_STORAGE) ? "total" : "no";
        if (tiene("android.permission.READ_MEDIA_IMAGES")) return "total";
        if (Build.VERSION.SDK_INT >= 34 && tiene("android.permission.READ_MEDIA_VISUAL_USER_SELECTED")) return "parcial";
        return "no";
    }

    private void responderPermiso(PluginCall call) {
        JSObject r = new JSObject();
        r.put("estado", estadoPermiso());
        call.resolve(r);
    }

    @PluginMethod
    public void permiso(PluginCall call) {
        responderPermiso(call);
    }

    @PluginMethod
    public void pedirPermiso(PluginCall call) {
        if ("total".equals(estadoPermiso())) {
            responderPermiso(call);
            return;
        }
        String alias = Build.VERSION.SDK_INT >= 34 ? "elegidos" : Build.VERSION.SDK_INT >= 33 ? "medios" : "viejo";
        requestPermissionForAlias(alias, call, "trasPermiso");
    }

    @PermissionCallback
    private void trasPermiso(PluginCall call) {
        responderPermiso(call);
    }

    /** Abre los ajustes de la app, por si el permiso quedó rechazado para siempre */
    @PluginMethod
    public void ajustes(PluginCall call) {
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getContext().getPackageName()));
            getActivity().startActivity(i);
            call.resolve();
        } catch (Throwable t) {
            call.reject("No se pudieron abrir los ajustes");
        }
    }

    /* ---------- Carpetas e imágenes del teléfono ---------- */

    private static final Uri IMAGENES = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
    private static final Uri VIDEOS = MediaStore.Video.Media.EXTERNAL_CONTENT_URI;

    private static String columnaRuta() {
        return Build.VERSION.SDK_INT >= 29 ? "relative_path" : "_data";
    }

    /** Ruta de la carpeta, siempre con la forma "Pictures/Algo/" */
    private static String ruta(String v) {
        if (v == null) return "";
        if (Build.VERSION.SDK_INT >= 29) return v;
        String raiz = Environment.getExternalStorageDirectory().getAbsolutePath() + "/";
        String p = v.startsWith(raiz) ? v.substring(raiz.length()) : v;
        int i = p.lastIndexOf('/');
        return i < 0 ? "" : p.substring(0, i + 1);
    }

    private static class Carpeta {
        int n = 0;
        long fecha = -1;
        String uri = "";
    }

    @PluginMethod
    public void carpetas(final PluginCall call) {
        fondo.execute(() -> {
            try {
                Map<String, Carpeta> m = new LinkedHashMap<>();
                for (Uri col : new Uri[] { IMAGENES, VIDEOS }) {
                    try (Cursor c = cr().query(col, new String[] { "_id", columnaRuta(), "date_modified" }, null, null, null)) {
                        while (c != null && c.moveToNext()) {
                            String r = ruta(c.getString(1));
                            Carpeta k = m.get(r);
                            if (k == null) {
                                k = new Carpeta();
                                m.put(r, k);
                            }
                            k.n++;
                            if (c.getLong(2) > k.fecha) {
                                k.fecha = c.getLong(2);
                                k.uri = ContentUris.withAppendedId(col, c.getLong(0)).toString();
                            }
                        }
                    }
                }
                JSArray a = new JSArray();
                for (Map.Entry<String, Carpeta> e : m.entrySet()) {
                    JSObject o = new JSObject();
                    o.put("ruta", e.getKey());
                    o.put("n", e.getValue().n);
                    o.put("fecha", e.getValue().fecha);
                    o.put("uri", e.getValue().uri);
                    a.put(o);
                }
                JSObject r = new JSObject();
                r.put("carpetas", a);
                call.resolve(r);
            } catch (Throwable t) {
                call.reject("No se pudieron leer las carpetas: " + t.getMessage());
            }
        });
    }

    private static class Archivo {
        long fecha;
        JSObject o;
    }

    @PluginMethod
    public void lista(final PluginCall call) {
        final String pedida = call.getString("ruta", "");
        fondo.execute(() -> {
            try {
                List<Archivo> l = new ArrayList<>();
                String donde = Build.VERSION.SDK_INT >= 29 ? "relative_path=?" : null;
                String[] args = donde == null ? null : new String[] { pedida };
                for (Uri col : new Uri[] { IMAGENES, VIDEOS }) {
                    try (Cursor c = cr().query(col, new String[] { "_id", columnaRuta(), "date_modified", "_display_name", "mime_type" }, donde, args, null)) {
                        while (c != null && c.moveToNext()) {
                            if (donde == null && !ruta(c.getString(1)).equals(pedida)) continue;
                            Archivo f = new Archivo();
                            f.fecha = c.getLong(2);
                            f.o = new JSObject();
                            f.o.put("uri", ContentUris.withAppendedId(col, c.getLong(0)).toString());
                            f.o.put("nombre", c.getString(3) == null ? "sin nombre" : c.getString(3));
                            f.o.put("mime", c.getString(4) == null ? "" : c.getString(4));
                            f.o.put("video", col == VIDEOS);
                            l.add(f);
                        }
                    }
                }
                Collections.sort(l, (x, y) -> Long.compare(y.fecha, x.fecha));
                JSArray a = new JSArray();
                for (Archivo f : l) a.put(f.o);
                JSObject r = new JSObject();
                r.put("archivos", a);
                call.resolve(r);
            } catch (Throwable t) {
                call.reject("No se pudo leer la carpeta: " + t.getMessage());
            }
        });
    }

    /** Miniatura en base64. Vacía si este Android no las ofrece: la app usa entonces la imagen completa. */
    @PluginMethod
    public void miniatura(final PluginCall call) {
        final String u = call.getString("uri", "");
        fondo.execute(() -> {
            JSObject r = new JSObject();
            r.put("base64", "");
            if (Build.VERSION.SDK_INT >= 29) {
                try {
                    Bitmap b = cr().loadThumbnail(Uri.parse(u), new Size(360, 360), null);
                    ByteArrayOutputStream s = new ByteArrayOutputStream();
                    b.compress(Bitmap.CompressFormat.JPEG, 82, s);
                    b.recycle();
                    r.put("base64", Base64.encodeToString(s.toByteArray(), Base64.NO_WRAP));
                } catch (Throwable t) {
                    // sin miniatura
                }
            }
            call.resolve(r);
        });
    }

    /* ---------- Leer un archivo por partes ---------- */

    @PluginMethod
    public void abrirLectura(PluginCall call) {
        try {
            if (entrada != null) entrada.close();
            entrada = cr().openInputStream(Uri.parse(call.getString("uri", "")));
            if (entrada == null) throw new Exception("no está disponible");
            call.resolve();
        } catch (Throwable t) {
            entrada = null;
            call.reject("No se pudo abrir el archivo: " + t.getMessage());
        }
    }

    @PluginMethod
    public void leer(PluginCall call) {
        try {
            if (entrada == null) throw new Exception("no hay un archivo abierto");
            byte[] b = new byte[PARTE];
            int n = 0;
            while (n < PARTE) {
                int k = entrada.read(b, n, PARTE - n);
                if (k < 0) break;
                n += k;
            }
            if (n == 0) {
                entrada.close();
                entrada = null;
            }
            JSObject r = new JSObject();
            r.put("base64", Base64.encodeToString(b, 0, n, Base64.NO_WRAP));
            call.resolve(r);
        } catch (Throwable t) {
            entrada = null;
            call.reject("No se pudo leer el archivo: " + t.getMessage());
        }
    }

    /* ---------- Guardar un archivo por partes (Android 10 o más nuevo) ---------- */

    @PluginMethod
    public void abrirEscritura(PluginCall call) {
        if (Build.VERSION.SDK_INT < 29) {
            call.reject("Para guardar hace falta Android 10 o más nuevo.");
            return;
        }
        descartar();
        try {
            String mime = call.getString("mime", "application/octet-stream");
            Uri col;
            String carpeta;
            if (mime.startsWith("image/")) {
                col = IMAGENES;
                carpeta = "Pictures/Mi Galeria";
            } else if (mime.startsWith("video/")) {
                col = VIDEOS;
                carpeta = "Movies/Mi Galeria";
            } else {
                col = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
                carpeta = "Download";
            }
            ContentValues v = new ContentValues();
            v.put("_display_name", call.getString("nombre", "archivo"));
            v.put("mime_type", mime);
            v.put("relative_path", carpeta);
            v.put("is_pending", Integer.valueOf(1));
            destino = cr().insert(col, v);
            if (destino == null) throw new Exception("el teléfono no respondió");
            salida = cr().openOutputStream(destino);
            if (salida == null) throw new Exception("no se pudo escribir");
            JSObject r = new JSObject();
            r.put("carpeta", carpeta);
            call.resolve(r);
        } catch (Throwable t) {
            descartar();
            call.reject("No se pudo crear el archivo: " + t.getMessage());
        }
    }

    @PluginMethod
    public void escribir(PluginCall call) {
        try {
            if (salida == null) throw new Exception("no hay un archivo abierto");
            salida.write(Base64.decode(call.getString("base64", ""), Base64.DEFAULT));
            call.resolve();
        } catch (Throwable t) {
            descartar();
            call.reject("No se pudo guardar: " + t.getMessage());
        }
    }

    @PluginMethod
    public void cerrarEscritura(PluginCall call) {
        try {
            if (salida == null) throw new Exception("no hay un archivo abierto");
            salida.close();
            salida = null;
            ContentValues v = new ContentValues();
            v.put("is_pending", Integer.valueOf(0));
            cr().update(destino, v, null, null);
            destino = null;
            call.resolve();
        } catch (Throwable t) {
            descartar();
            call.reject("No se pudo terminar de guardar: " + t.getMessage());
        }
    }

    private void descartar() {
        try {
            if (salida != null) salida.close();
        } catch (Throwable t) {
            // nada
        }
        try {
            if (destino != null) cr().delete(destino, null, null);
        } catch (Throwable t) {
            // nada
        }
        salida = null;
        destino = null;
    }

    /* ---------- Huella ---------- */

    /** Nivel de seguridad que ofrece el lector, o 0 si no hay huella registrada */
    private int nivelHuella() {
        if (Build.VERSION.SDK_INT < 30) return 0;
        BiometricManager b = getContext().getSystemService(BiometricManager.class);
        if (b == null) return 0;
        int fuerte = BiometricManager.Authenticators.BIOMETRIC_STRONG;
        int comun = BiometricManager.Authenticators.BIOMETRIC_WEAK;
        if (b.canAuthenticate(fuerte) == BiometricManager.BIOMETRIC_SUCCESS) return fuerte;
        if (b.canAuthenticate(comun) == BiometricManager.BIOMETRIC_SUCCESS) return comun;
        return 0;
    }

    @PluginMethod
    public void hayHuella(PluginCall call) {
        JSObject r = new JSObject();
        r.put("hay", nivelHuella() != 0);
        call.resolve(r);
    }

    @PluginMethod
    public void huella(final PluginCall call) {
        final int nivel = nivelHuella();
        final Activity act = getActivity();
        if (nivel == 0 || act == null || Build.VERSION.SDK_INT < 30) {
            call.reject("No hay una huella registrada en el teléfono.");
            return;
        }
        final boolean[] listo = { false };
        act.runOnUiThread(() -> {
            try {
                BiometricPrompt p = new BiometricPrompt.Builder(act)
                    .setTitle("Mi Galería")
                    .setSubtitle(call.getString("motivo", "Confirmá que sos vos"))
                    .setAllowedAuthenticators(nivel)
                    .setNegativeButton("Usar la combinación", act.getMainExecutor(), (d, w) -> resultado(call, listo, false))
                    .build();
                p.authenticate(new CancellationSignal(), act.getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                    @Override
                    public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                        resultado(call, listo, true);
                    }

                    @Override
                    public void onAuthenticationError(int errorCode, CharSequence errString) {
                        resultado(call, listo, false);
                    }
                });
            } catch (Throwable t) {
                resultado(call, listo, false);
            }
        });
    }

    private void resultado(PluginCall call, boolean[] listo, boolean ok) {
        if (listo[0]) return;
        listo[0] = true;
        JSObject r = new JSObject();
        r.put("ok", ok);
        call.resolve(r);
    }

    /** Con el bloqueo puesto, no deja ver la galería en la lista de apps recientes (Android 13 o más nuevo) */
    @PluginMethod
    public void ocultarEnRecientes(PluginCall call) {
        final boolean si = Boolean.TRUE.equals(call.getBoolean("si", false));
        final Activity act = getActivity();
        if (act != null && Build.VERSION.SDK_INT >= 33) act.runOnUiThread(() -> act.setRecentsScreenshotEnabled(!si));
        call.resolve();
    }

    /* ---------- Lo que otras apps comparten ---------- */

    @Override
    protected void handleOnNewIntent(Intent intent) {
        super.handleOnNewIntent(intent);
        if (anotar(intent)) notifyListeners("recibido", new JSObject());
    }

    private boolean anotar(Intent it) {
        if (it == null) return false;
        // Al volver desde "apps recientes" Android repite el pedido viejo: no es algo nuevo
        if ((it.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return false;
        List<Uri> l = new ArrayList<>();
        String texto = null;
        if (Intent.ACTION_SEND.equals(it.getAction())) {
            Uri u = it.<Uri>getParcelableExtra(Intent.EXTRA_STREAM);
            if (u != null) l.add(u);
            else texto = it.getStringExtra(Intent.EXTRA_TEXT);
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(it.getAction())) {
            ArrayList<Uri> us = it.<Uri>getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (us != null) l.addAll(us);
        }
        if (l.isEmpty() && texto == null) return false;
        it.setAction(Intent.ACTION_MAIN);
        recibidos.clear();
        recibidos.addAll(l);
        textoRecibido = texto;
        return true;
    }

    @PluginMethod
    public void recibido(PluginCall call) {
        JSObject r = new JSObject();
        r.put("texto", textoRecibido == null ? "" : textoRecibido);
        JSArray a = new JSArray();
        for (Uri u : recibidos) {
            JSObject o = new JSObject();
            o.put("uri", u.toString());
            String mime = null;
            try {
                mime = cr().getType(u);
            } catch (Throwable t) {
                // queda sin tipo
            }
            o.put("mime", mime == null ? "" : mime);
            o.put("nombre", nombreDe(u));
            a.put(o);
        }
        r.put("archivos", a);
        recibidos.clear();
        textoRecibido = null;
        call.resolve(r);
    }

    private String nombreDe(Uri u) {
        String nombre = "imagen";
        try (Cursor c = cr().query(u, null, null, null, null)) {
            if (c != null) {
                int i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (i >= 0 && c.moveToFirst() && c.getString(i) != null) nombre = c.getString(i);
            }
        } catch (Throwable t) {
            // queda el nombre genérico
        }
        return nombre;
    }
}

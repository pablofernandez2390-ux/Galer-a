// Lo ejecuta Capacitor solo, al sincronizar. Declara los permisos y lo que la app recibe de otras.
const fs = require('fs'), path = require('path');
const p = path.join(__dirname, '..', 'android', 'app', 'src', 'main', 'AndroidManifest.xml');
if (fs.existsSync(p)) {
  let s = fs.readFileSync(p, 'utf8');
  if (!s.includes('READ_MEDIA_IMAGES')) {
    const permisos = `
    <uses-permission android:name="android.permission.READ_MEDIA_IMAGES" />
    <uses-permission android:name="android.permission.READ_MEDIA_VIDEO" />
    <uses-permission android:name="android.permission.READ_MEDIA_VISUAL_USER_SELECTED" />
    <uses-permission android:name="android.permission.READ_EXTERNAL_STORAGE" android:maxSdkVersion="32" />
    <uses-permission android:name="android.permission.USE_BIOMETRIC" />
`;
    const filtro = (a, tipo) => `
            <intent-filter>
                <action android:name="android.intent.action.${a}" />
                <category android:name="android.intent.category.DEFAULT" />
                <data android:mimeType="${tipo}" />
            </intent-filter>`;
    if (!s.includes('</activity>') || !s.includes('</manifest>')) throw new Error('El manifiesto no tiene la forma esperada');
    s = s.replace('</activity>', filtro('SEND', 'text/plain') + filtro('SEND', 'image/*') + filtro('SEND', 'video/*') + filtro('SEND_MULTIPLE', 'image/*') + filtro('SEND_MULTIPLE', 'video/*') + '\n        </activity>');
    s = s.replace('</manifest>', permisos + '</manifest>');
    fs.writeFileSync(p, s);
    console.log('Manifiesto: permisos de fotos y huella, y recepción desde Compartir');
  }
}

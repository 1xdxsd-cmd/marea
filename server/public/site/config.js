// Ajustes de la web pública de Marea. Cambia aquí y recarga; no hace falta tocar nada más.
window.MAREA_SITE = {
  // Enlace al APK. Por defecto el servidor lo sirve desde server/public/downloads/marea.apk.
  // También puede ser una URL completa (por ejemplo, la de un release de GitHub).
  apkUrl: '/downloads/marea.apk',

  // Versión que se muestra junto al botón de descarga (la del APK: marea-1.0.N.apk → '1.0.N').
  version: '1.0',

  // Número del APK que subiste (el N de marea-1.0.N.apk). Si es mayor que el de la app instalada,
  // la app avisa que hay una versión nueva. Cámbialo cada vez que subas un marea.apk nuevo;
  // con 0 no se avisa nada.
  versionCode: 0,

  // Novedades que muestra el aviso dentro de la app (opcional).
  notes: 'Temporizador para dormir, letras palabra por palabra, efectos de sonido, widget y Android Auto.',

  // Opcional: enlace para "Hablar con mi proveedor" (WhatsApp, Instagram, correo...).
  // Ejemplo: 'https://wa.me/5215512345678'. Si lo dejas vacío, el botón no aparece.
  contactUrl: '',

  // Nombre que aparece en el pie: "© 2026 Anthony. Todos los derechos reservados."
  owner: 'Anthony',
};

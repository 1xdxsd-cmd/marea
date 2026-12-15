# Servidor de acceso de Marea (cuentas + planes Individual / Dúo / Familiar)

Controla quién puede usar la app:

1. Cada persona **crea una cuenta** en la app (nombre, correo y contraseña) o inicia sesión.
2. Dentro de la app, en **Cuenta → Suscripción**, pone el **código de invitación** (`MAREA-XXXX-XXXX`)
   que le diste. Con eso su cuenta ocupa un cupo del plan y puede usar la app.
3. Tú administras todo desde la **web de administración** (`/admin`): crear planes, cambiar de
   plan, generar códigos, cancelar invitaciones, revocar miembros y ver las cuentas.

| Plan | Cupos |
|------|-------|
| `solo` (Individual) | 1 |
| `duo` (Dúo) | 2 |
| `family` (Familiar) | 6 |

Sin código activo la cuenta usa el **plan gratis** de la app (anuncios cada 3 canciones y hasta 6
saltos por hora). Con código es **Premium** (sin anuncios, saltos sin límite y ecualizador). Si
revocas a alguien o desactivas el plan, vuelve al plan gratis en su próxima verificación.

## Instalar / actualizar

```bash
cd server
npm install
node index.js         # en Pterodactyl usa SERVER_PORT y escucha en 0.0.0.0
```

**Pterodactyl (egg de Node):** sube el *contenido* de `server/` directo a `/home/container`
(`index.js`, `server.js`, `db.js`, `cli.js`, `apk.js`, `package.json`, `package-lock.json` y las carpetas
`music/` y `public/`),
sin `node_modules` (el panel corre `npm install`). Pon `MAIN_FILE` = `index.js`; con `server.js` el
panel intenta arrancarlo con `tsx`. No hace falta configurar el puerto: se usa el que asigna el panel.

Variables: `SERVER_PORT` o `PORT` (1753 por defecto), `HOST`, `MAREA_DB` (ruta del archivo SQLite, `marea.db` por defecto).

**Actualizar desde la versión anterior:** reemplaza `index.js`, `db.js`, `server.js`, `cli.js`, `package.json` y
copia la carpeta `public/`. La base de datos ahora se llama `marea.db`; si quieres conservar la de
la versión anterior, renómbrala a `marea.db` antes de arrancar (las tablas nuevas se crean solas).
Los códigos nuevos empiezan con `MAREA-`.

### HTTPS

La app bloquea tráfico sin cifrar, así que publica el servidor detrás de HTTPS (Caddy, nginx o el
proxy de tu panel). La web de administración también debe abrirse por HTTPS para que la contraseña
viaje cifrada.

## Web pública (landing)

La raíz del dominio (`https://tu-servidor/`) muestra la página de Marea con el botón **Descargar APK**.
Los archivos están en `public/site/`.

- **Subir el APK:** copia el archivo a `public/downloads/marea.apk` (en Pterodactyl, con el
  administrador de archivos). Se descarga desde `/downloads/marea.apk`. Mientras no exista, el botón
  avisa que estará disponible pronto. Para actualizar, reemplaza el archivo con el mismo nombre.
- **Cambiar enlace, versión o contacto:** edita `public/site/config.js` (`apkUrl`, `version`,
  `contactUrl` para el botón "Hablar con mi proveedor", `owner` para el pie).
- **Aviso de actualización en la app:** solo sube el APK nuevo (a `public/downloads/`, `public/` o la
  carpeta principal; el nombre no importa). El servidor toma el más reciente, lee su versión de adentro
  del archivo y la app avisa sola. En `config.js` puedes poner `notes` con las novedades.
- Precios de los planes: en `public/site/index.html`, sección `id="planes"`.
- Opcional: `MAREA_DOWNLOADS` cambia la carpeta de descargas.

## Web de administración

Abre `https://tu-servidor/admin`.

**Primera vez:** al arrancar sin ningún administrador, la consola muestra:

```
Todavía no hay administrador. Abre /admin y usa este código de configuración: 123456
```

En la web pon ese código, tu nombre, correo y contraseña. Esa cuenta queda como administrador
(y también sirve para entrar a la app). Si ya te registraste en la app, usa el mismo correo y
contraseña. Para ver el código otra vez escribe `admin:setup` en la consola.

Desde la web puedes:

- Crear un plan (nombre + Individual / Dúo / Familiar).
- Cambiar el plan, desactivarlo (bloquea a todos) o reactivarlo.
- Generar un código de invitación para una persona (7 días por defecto) y copiarlo.
- Cancelar invitaciones pendientes.
- Revocar a un miembro (libera su cupo).
- Ver las cuentas registradas y su suscripción.

## Consola (opcional)

Los comandos de antes siguen funcionando en la consola del panel o con `node cli.js`:

```
family:new "<nombre>" <solo|duo|family>   Crea un plan
family:plan <familiaId> <solo|duo|family> Cambia el plan
family:off <familiaId> / family:on <id>   Desactiva / reactiva
invite <familiaId> "<nombre>" [dias]      Genera un código
revoke <miembroId>                        Quita el acceso a un miembro
list                                      Planes, miembros e invitaciones
users                                     Cuentas registradas
admin:grant <email> / admin:remove <email> Da o quita acceso a la web
```

## Conectar la app

Compila el APK apuntando a tu servidor (`MAREA_ACCESS_URL`, ya configurado como secreto en GitHub
Actions):

```bash
./gradlew assembleRelease -PMAREA_ACCESS_URL=https://marea.tudominio.com
```

## API

App:

- `POST /v1/auth/register` `{ name, email, password, deviceId, deviceName, legacyToken? }` → `{ token, user, subscription }`
- `POST /v1/auth/login` `{ email, password, deviceId, deviceName, legacyToken? }` → `{ token, user, subscription }`
- `POST /v1/auth/logout` con `Authorization: Bearer <token>`
- `GET /v1/me` con `Authorization: Bearer <token>` → `{ ok, user, subscription }` o `401`
- `POST /v1/subscription/redeem` `{ code }` con `Authorization: Bearer <token>` → `{ ok, subscription }`
- `subscription` = `{ active, plan, planLabel, family, label }` o `null`.
- `legacyToken`: si el teléfono ya había canjeado un código con la versión anterior, ese cupo pasa
  a la cuenta al iniciar sesión (no hace falta un código nuevo).
- Se mantienen `POST /v1/redeem` y el `GET /v1/me` con token de miembro para las versiones
  anteriores de la app.
- Límites por IP: 20 intentos de inicio de sesión / registro y 10 canjes cada 15 min.

Web de administración (`/admin/api/*`, cookie `HttpOnly` + `SameSite=Strict`, solo cuentas admin):
`GET /session`, `POST /login`, `POST /setup`, `POST /logout`, `GET /state`, `POST /families`,
`PATCH /families/:id`, `POST /families/:id/invites`, `DELETE /invites/:code`,
`POST /members/:id/revoke`.

## Límites honestos

El servidor decide quién *entra* a la app, pero el audio lo obtiene la app directamente de
YouTube, no de tu servidor. Alguien con el APK y conocimientos técnicos podría recompilarlo
sin esta verificación. Por eso, **no publiques el APK** en grupos abiertos: compártelo solo con
tu familia. Sin conexión, la app deja usarse hasta 7 días desde la última verificación.

## Marea web (iPhone y cualquier navegador)

La misma app, en el navegador: **`https://tu-servidor/app/`**. En iPhone se abre en Safari y se instala
con **Compartir → Agregar a inicio**: queda con su ícono, a pantalla completa y con controles en la
pantalla de bloqueo. Se entra con la misma cuenta de la app, y los **Me gusta, playlists e historial**
se sincronizan con la app de Android (usa el mismo respaldo en la nube).

Qué trae: búsqueda con sugerencias, reproductor con fondo del color de la portada, letra en vivo
(palabra por palabra cuando la fuente la trae, línea por línea si no), Tu radio semanal / mensual,
radios de artistas, artistas similares, Lo más sonado (Top México), radio infinita, playlists y fila.

### Cómo saca la música

El servidor busca en YouTube Music / YouTube con [youtubei.js](https://github.com/LuanRT/YouTube.js) y
entrega el audio AAC (el que reproduce el iPhone) por `/v1/music/stream/...`. Como YouTube amarra cada
enlace a la IP del servidor, **el audio pasa por tu servidor**: cuenta ~4 MB por canción de ancho de banda.

**Revisión rápida:** abre `https://tu-servidor/v1/music/diag`. Si dice `"search": true` y
`"stream": true`, todo funciona. Si `stream` es `false`, YouTube está bloqueando la IP de tu servidor
(pasa con algunos hostings); el detalle dice qué respondió cada cliente.

### Caché de audio y descargas

Para que las canciones empiecen rápido y no se corten, el servidor baja cada canción completa a la
carpeta `audio-cache/` (junto a `marea.db`) con varias descargas en paralelo, y adelanta la siguiente
de la fila. Las que nadie escucha se borran solas al pasar de **1500 MB**
(cámbialo con `MAREA_AUDIO_CACHE_MB`; revisa el límite de disco de tu servidor en el panel).

En la web, cada canción o playlist se puede **descargar** (••• → Descargar, o el botón de la playlist)
para escucharla sin internet, con su letra. Se guardan en el teléfono, en Biblioteca → Descargas.

### Marea Casa (audio por el internet de tu casa)

Si YouTube no entrega canciones completas a la IP del hosting, una PC de tu casa que esté siempre
prendida puede hacer de puente: corre **Marea Casa** (carpeta `casa/` del repositorio), que se conecta
a este servidor por WebSocket en `/v1/relay` (no hay que abrir puertos). Mientras esté conectada, todo
lo de YouTube sale por la IP de casa. La clave se muestra en la consola al arrancar
("Clave de Marea Casa…") y se guarda en `marea-casa.key` (o defínela con `MAREA_RELAY_KEY`).
El diagnóstico muestra `"casa": {"connected": true}`. La PC solo acepta pedir cosas a YouTube/Google.

### Si sale `LOGIN_REQUIRED` (YouTube bloquea la IP del hosting)

Muchos hostings tienen IPs que YouTube marca como "robot". Se arregla con las cookies de una cuenta
de YouTube (**usa una cuenta de repuesto**, no la personal):

1. En la computadora, abre Chrome en modo incógnito, entra a youtube.com e inicia sesión con esa cuenta.
2. Con la extensión **Get cookies.txt LOCALLY**, exporta las cookies de youtube.com.
3. Cierra esa ventana de incógnito **sin cerrar sesión** (si cierras sesión, las cookies dejan de servir).
4. Sube el archivo como `youtube-cookies.txt` a `/home/container` (junto a `index.js`) y reinicia.
5. Abre `/v1/music/diag`: debe decir `"cookies": true` y `"stream": true`.

Si `/v1/music/diag?all=1` dice que ningún método da la canción **completa** (por ejemplo YTMUSIC
"solo el primer minuto"), la IP del hosting está marcada. La solución es salir a YouTube por una IP de
casa (residencial) con `MAREA_YT_PROXY=http://usuario:clave@host:puerto`: desde una IP de casa los
métodos de teléfono (ANDROID_VR, IOS) entregan la canción completa sin cookies.

### Ajustes (variables del panel)

| Variable | Qué hace |
|----------|----------|
| `MAREA_WEB_FREE=1` | Abre la web también al plan gratis. Por defecto es solo para cuentas **Premium** (la web no tiene anuncios). |
| `MAREA_YT_PROXY` | Proxy HTTP para hablar con YouTube (si la IP del hosting está bloqueada). |
| `MAREA_YT_COOKIE` | Cookies de YouTube como encabezado, en lugar del archivo `youtube-cookies.txt`. |
| `MAREA_AUDIO_CACHE_MB` | Espacio máximo para la caché de audio del servidor (1500 por defecto). |
| `MAREA_CHART_PLAYLIST` | Id de la playlist de Deezer para "Lo más sonado" (por defecto `1111142361`, Top México). |

Requisitos: Node 18 o más nuevo (recomendado 20+) y HTTPS (Safari no instala la app sin HTTPS).

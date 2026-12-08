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
(`index.js`, `server.js`, `db.js`, `cli.js`, `package.json`, `package-lock.json` y la carpeta `public/`),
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
- **Aviso de actualización en la app:** al subir un `marea.apk` nuevo (por ejemplo `marea-1.0.57.apk`),
  pon `versionCode: 57` y `version: '1.0.57'` (y `notes` si quieres) en `config.js`. La app consulta `/v1/app-version` y, si su versión es menor,
  muestra el aviso con el botón para descargar.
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

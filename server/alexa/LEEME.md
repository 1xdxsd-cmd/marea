# Marea en Alexa

Con esta skill le hablas a tu Echo y suena Marea:

- **"Alexa, pídele a marea que ponga Bad Bunny"**: busca la canción y sigue con la radio de YouTube Music.
- **"Alexa, pídele a marea la radio de Karol G"**: canciones del artista y luego similares.
- **"Alexa, pausa"**, **"Alexa, continúa"**, **"Alexa, siguiente"**, **"Alexa, anterior"**
- **"Alexa, pregúntale a marea qué canción es"**

La skill va dentro del **servidor de cuentas** (el `server.js` de Pterodactyl). Ese servidor arranca solo el motor de audio (`alexa/audio-server.js`, en 127.0.0.1:5181) y le reenvía `/alexa` y `/alexa/audio`.

---

## 1. Subir los archivos (Pterodactyl, servidor de cuentas)

1. Sube el `server.js` nuevo (reemplaza al actual).
2. Sube la carpeta **`alexa/`** completa junto a `server.js`: `engine.js`, `audio-server.js`, `alexa.js`, `setup-bins.js` y `setup-pot.js`.
3. Reinicia el servidor. La **primera vez** baja solo **yt-dlp** y **ffmpeg** a `alexa/bin/` (tarda ~1 min) y prepara el servidor de tokens (bgutil). En la consola debe salir:
   - `[alexa] yt-dlp listo`, `[alexa] ffmpeg listo`
   - `alexa: /alexa listo ..., audio MP3 con ffmpeg`
   - `Marea escuchando en 127.0.0.1:5181`

Si no puede descargarlos, súbelos a mano a `alexa/bin/`: **yt-dlp_linux** (de github.com/yt-dlp/yt-dlp/releases) renombrado `yt-dlp`, y el `ffmpeg` *amd64 static* de johnvansickle.com/ffmpeg.

Opcional: `alexa/marea.env` acepta la configuración del motor de audio (por ejemplo `MAREA_PROXY=socks5://...` para salir por WARP).

## 2. HTTPS

**Ya está listo:** el túnel de Cloudflare `marea.ventasthalia.com` apunta al servidor de cuentas.
Abre https://marea.ventasthalia.com/alexa. Si sale `{"error":"usa POST"}`, la skill está lista para Amazon.

**Importante si usas un Worker de Cloudflare (como `demo`):** el Worker cambia el nombre del servidor al reenviar la petición, así que pon en `alexa/marea.env`:
`ALEXA_PUBLIC_URL=https://marea.ventasthalia.com`
Sin esto la Echo recibe una dirección de audio que no existe y falla con `MEDIA_ERROR_INVALID_REQUEST` sin llegar a pedirla.

## 3. Crear la skill en Amazon

1. Entra a <https://developer.amazon.com/alexa/console/ask> con **la misma cuenta de Amazon que usa tu Echo**.
2. **Create Skill**
   - Nombre: `Marea`
   - Idioma: **Spanish (MX)**. Tiene que ser el mismo idioma de tu Echo; revísalo en la app Alexa → Dispositivo → Idioma. Si tu Echo dice *Español (Estados Unidos)*, elige Spanish (US).
   - Tipo: **Other → Custom**
   - Hosting: **Provision your own**
   - Plantilla: **Start from Scratch**
3. Menú izquierdo **Interfaces**: activa **Audio Player** y dale **Save Interfaces**.
4. Menú izquierdo **Interaction Model → JSON Editor**: borra lo que hay, pega todo el contenido de `modelo-es-MX.json` y dale **Save Model** y luego **Build Model**.
5. Menú izquierdo **Endpoint**: elige **HTTPS**.
   - Default Region: `https://marea.ventasthalia.com/alexa` (o la URL de trycloudflare + `/alexa`).
   - Certificado: *"My development endpoint is a sub-domain of a domain that has a wildcard certificate from a certificate authority"*.
   - Dale **Save Endpoints**.
6. Copia el **Skill ID** (arriba, "Copy Skill ID") y ponlo en las variables del servidor (pestaña Startup) o en `alexa/marea.env`:
   `ALEXA_SKILL_ID=amzn1.ask.skill.xxxxxxxx`
   Con esto el servidor rechaza peticiones de cualquier otra skill. Reinicia el servidor.
7. Pestaña **Test**: cambia *Off* a **Development**.

Listo: tu Echo ya puede usar la skill. No hay que publicarla. En modo *Development* funciona en los dispositivos de tu cuenta.

## 4. Probar

- En la pestaña **Test** de la consola escribe `abre marea` y luego `pon bad bunny`. El simulador no reproduce audio, pero muestra la respuesta.
- En la Echo di: **"Alexa, abre marea"** y después **"pon Peso Pluma"**.

## Si algo falla

| Síntoma | Causa probable |
|---|---|
| "Hubo un problema con la respuesta de la skill" | El endpoint no responde o no es HTTPS. Revisa la URL y que el servidor esté encendido. En la consola debe aparecer `[alexa]`. |
| `[alexa] rechazada: skill desconocida` | El `ALEXA_SKILL_ID` no coincide con el ID de la skill. |
| `[alexa] rechazada: ...firma...` | La petición no viene de Amazon (normal si la abres en el navegador). |
| Dice "Poniendo…" pero no suena | El servidor no pudo sacar el audio. Revisa las líneas `[/audio]` y `[alexa] ffmpeg` en la consola. |
| La Echo no entiende "marea" | Prueba con "Alexa, abre marea" y luego pide la canción. |

Seguridad: solo Amazon puede llamar a `/alexa`, porque cada petición se verifica con la firma de Amazon. Para pruebas locales sin Amazon se pone `ALEXA_VERIFY=0`; **nunca lo uses en el servidor real**.

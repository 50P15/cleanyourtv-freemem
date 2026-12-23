# cleanyourtv-freemem

Fork personal de [CleanYourTV](https://github.com/Gathin23/cleanyourtv) pensado sobre todo para **teles y
boxes Android TV lentos**, con 1-2 GB de RAM, que se atascan con apps abiertas en segundo plano.

Añade al launcher **Liberar memoria** y el asistente **Configurar este aparato**, para instalarlo sin ordenador.

## Qué hace

Cierra con `am force-stop` las apps que quedan en segundo plano y algunas de sistema que vuelven a
abrirse solas. Usa la depuración ADB del propio aparato (`127.0.0.1:5555`); no se conecta a nada más.
Después muestra cuántas apps ha cerrado y la memoria libre.

Nunca cierra:
- el launcher ni la app que tienes en pantalla;
- las apps con un servicio de accesibilidad activo ni las persistentes;
- las de la lista `free_memory_never_close`, como el Bluetooth (sin él el mando deja de responder),
  Google Play Services o Chromecast.

También puede limitar los procesos que Android guarda en caché (`cache_limit`).

## Cómo se usa

- **Desde el menú:** mantén OK sobre **Ajustes** y elige **Liberar memoria**. La primera vez pulsa
  **Autorizar** y, en el aviso «¿Permitir depuración USB?», marca «Permitir siempre».
- **Con el mando:** mantén pulsado **Home** dentro de cualquier app. Viene activado; se apaga en Ajustes del
  launcher («Liberar memoria con Home mantenido») y necesita el servicio de los botones Inicio y Ajustes
  (`HOME_KEY_SERVICE=1` al instalar).
- **Apps que no se cierran:** en Ajustes del launcher, «Apps que Liberar memoria no cierra» abre la lista de
  apps para marcarlas. También se puede hacer desde el menú de cada app (mantén OK sobre ella): «No cerrar al
  liberar memoria». Un tema o el `config.json` de un modelo pueden añadir las suyas con `free_memory_keep_apps`.

## Antes de instalarlo

- **La depuración por red tiene que quedarse activada.** Cualquiera que llegue al puerto 5555 desde tu red
  puede pedir acceso de depuración a la tele, aunque tendrías que aceptarlo en pantalla. Úsalo solo en una
  red de confianza. Por este motivo el proyecto original no incluye esta función.
- El launcher pide el permiso `INTERNET`. Lo usa para conectarse a la propia tele y, solo si pulsas «Buscar listas
  más nuevas en GitHub» en el asistente, para descargar el archivo de listas de este repositorio.

## Ramas

| Rama | Para qué |
|---|---|
| `freemem` | La función, activada por defecto. Es la base para otros aparatos. |
| `tv-moor2` | Mi configuración para una TV Xiaomi MiTV-MOOR2 (Android 11). |
| `mibox` | Mi configuración para una Mi Box S 3ª gen (MiTV-AFMU0, Android 14). |

## Instalar

Con la depuración por red activada en el aparato:

```sh
git checkout freemem    # o tv-moor2 / mibox
cd launcher
TV_HOST=192.168.1.50 ./build-and-install.sh
```

### Sin ordenador: «Configurar este aparato»

Instala el APK, ábrelo desde la lista de apps y sigue el asistente, que se abre solo la primera vez. Si no, está en
Ajustes del launcher. Explica paso a paso cómo activar las Opciones de desarrollador y la depuración por red.
Después:

1. Pone el launcher como Inicio y activa las ayudas del mando.
2. Propone la lista de debloat de `examples/` probada en tu modelo y los ajustes del launcher de ese modelo
   (`config.json`), sin pisar los que ya tengas. Las listas de otros modelos parecidos solo salen si las pides
   (o si tu modelo no tiene lista), con un aviso. «Solo configurar el lanzador» no desactiva ninguna app.
   Las apps opcionales de la lista (líneas comentadas) salen en una lista con casillas, sin marcar.
   «Buscar listas más nuevas en GitHub» descarga [`lists/debloat-lists.tsv`](../lists/debloat-lists.tsv) de este
   repositorio, por si se han añadido modelos o cambios después de tu APK.
3. Enseña el plan y no cambia nada hasta pulsar **Aplicar**. **Deshacer todo** lo devuelve todo como estaba.

Todo lo demás (requisitos, desinstalar, temas, configuración) está en la
[documentación del proyecto original](../README.md) y en [docs/launcher.md](../docs/launcher.md).

## Idiomas

Lo que añade el fork está en alemán, español, francés, hebreo, inglés, italiano y ruso; en los demás idiomas sale
en inglés. Para traducirlo a otro, mira [TRANSLATING.md](TRANSLATING.md): es un solo archivo y se envía con un
pull request.

## Créditos

- [CleanYourTV](https://github.com/Gathin23/cleanyourtv), de Gathin (MIT).
- El cliente ADB (`SelfAdb.java`) se basa en [SferaDev/android-tv](https://github.com/SferaDev/android-tv) (MIT).

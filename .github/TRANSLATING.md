# Translating cleanyourtv-freemem

*(English below)*

## Español

Lo que añade este fork (Liberar memoria, Configurar este aparato, apps que no se cierran) tiene sus textos en un
solo archivo, [`launcher/app/src/main/res/values/strings_fork.xml`](../launcher/app/src/main/res/values/strings_fork.xml),
unas 93 frases. Lo demás del launcher se traduce en el [proyecto original](https://github.com/Gathin23/cleanyourtv)
(`docs/workflows/translation.md`).

Ya traducido: alemán, español, francés, hebreo, italiano y ruso.

1. Copia `values/strings_fork.xml` a `values-<idioma>/strings_fork.xml` (por ejemplo `values-pt`). La carpeta
   tiene que existir ya, es decir, el launcher original tiene que estar traducido a ese idioma.
2. Traduce el texto entre las etiquetas. No cambies los `name` ni los marcadores (`%1$s`, `%2$d`): puedes moverlos
   dentro de la frase, pero tienen que estar todos. Escapa el apóstrofo recto como `\'` y las comillas rectas
   como `\"`, o usa comillas tipográficas (« », “ ”, ’).
3. Puedes dejar frases sin traducir: se verán en inglés.
4. Comprueba con `python3 -m pytest tests/test_fork_translations.py` y abre un pull request contra la rama
   `freemem`. Si puedes, añade una captura de la tele con el idioma puesto.

## English

This fork's own strings (Free up memory, Set up this TV, the apps Free up memory never closes) live in one file,
[`values/strings_fork.xml`](../launcher/app/src/main/res/values/strings_fork.xml), about 85 strings. The rest of
the launcher is translated upstream (`docs/workflows/translation.md` in Gathin23/cleanyourtv).

1. Copy `values/strings_fork.xml` to `values-<language>/strings_fork.xml`; the folder must already exist.
2. Translate the text between the tags. Keep every `name` and every specifier (`%1$s`, `%2$d`). Escape a
   straight apostrophe as `\'` and a straight quote as `\"`, or use typographic quotes.
3. A string left out shows in English.
4. Run `python3 -m pytest tests/test_fork_translations.py` and open a pull request against `freemem`, with a
   screenshot from a TV in that language if you can.

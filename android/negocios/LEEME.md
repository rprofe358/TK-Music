# Copias de TK-Music para negocios

Cada negocio recibe su propia app: es TK-Music por dentro, pero con el nombre, el ícono, el logo y
el color del negocio puestos de fábrica. Quien la usa no puede cambiarlos, porque la app no trae
opciones para eso. Cada copia es una app aparte (`org.sonora.mobile.<id>`), así que se puede
instalar junto a TK-Music y junto a la de otro negocio sin que choquen. Las copias no se actualizan
solas desde TK-Music.

## Agregar un negocio

1. Consigue el logo en PNG, mejor con fondo transparente, y el color de la marca.
2. Arma su carpeta:

   ```sh
   python3 android/negocios/nuevo.py panaderia-juanito \
       --nombre "Panadería Juanito" --color "#C8102E" --logo logo.png
   ```

   Queda `android/negocios/panaderia-juanito/` con:

   | Archivo | Qué es |
   |---|---|
   | `negocio.properties` | `nombre` (como se ve en la TV y el teléfono), `color` (#RRGGBB) e `id` opcional |
   | `res/mipmap-xxxhdpi/ic_launcher_foreground.png` | el ícono (432×432, lo importante en el centro) |
   | `res/values/colors.xml` | el fondo del ícono |
   | `res/drawable-xhdpi/banner.png` | el banner de Android TV (640×360) |
   | `res/drawable-nodpi/marca.png` | el logo de la entrada y del menú lateral |

   Cualquiera de esos archivos se puede reemplazar a mano por uno hecho en Illustrator o Photoshop,
   con el mismo nombre y tamaño.

3. Sube la carpeta al repo y compila la copia en GitHub: **Actions → Android → Run workflow**,
   escribe la carpeta en «negocio» y dale a Run. Al terminar, el APK (`<carpeta>.apk`) queda en los
   artefactos de esa ejecución.

   En un PC con el SDK de Android: `TK_NEGOCIO=panaderia-juanito gradle assembleRelease`.

`ejemplo/` es un negocio de prueba para ver cómo queda.

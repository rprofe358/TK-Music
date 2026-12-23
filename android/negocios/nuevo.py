#!/usr/bin/env python3
"""Arma la carpeta de un negocio para su copia de TK-Music, a partir de su logo y su color.

    python3 android/negocios/nuevo.py panaderia-juanito \
        --nombre "Panadería Juanito" --color "#C8102E" --logo logo.png

Deja en android/negocios/<carpeta>/ el negocio.properties y los recursos que tapan los de
TK-Music: el ícono del teléfono, el banner de la TV, el logo de la entrada y el fondo del ícono.
Después se compila con TK_NEGOCIO=<carpeta> (o desde Actions, ver LEEME.md). Necesita Pillow.
"""

import argparse
import pathlib
import sys

from PIL import Image, ImageDraw, ImageFont

HERE = pathlib.Path(__file__).resolve().parent
# Android recorta el ícono adaptable: lo importante cabe en el círculo de 264 px de 432.
ICON = 432
ICON_SAFE = 250
BANNER = (640, 360)
LOGO = 512
FONT = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"


def hex_color(value: str) -> tuple[int, int, int]:
    value = value.strip().lstrip("#")
    if len(value) != 6:
        sys.exit("El color va como #RRGGBB, por ejemplo #C8102E")
    return tuple(int(value[i : i + 2], 16) for i in (0, 2, 4))


def fit(image: Image.Image, box: int) -> Image.Image:
    """El logo, sin deformarlo, dentro de un cuadrado de `box` píxeles."""
    image = image.copy()
    image.thumbnail((box, box), Image.LANCZOS)
    return image


def light(rgb: tuple[int, int, int]) -> bool:
    r, g, b = rgb
    return 0.2126 * r + 0.7152 * g + 0.0722 * b > 150


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("carpeta", help="nombre corto, sin espacios (panaderia-juanito)")
    parser.add_argument("--nombre", required=True, help="como se ve en el TV y el teléfono")
    parser.add_argument("--color", required=True, help="color de la marca, #RRGGBB")
    parser.add_argument("--logo", required=True, help="PNG del logo, mejor con fondo transparente")
    parser.add_argument("--fondo", default="#FFFFFF", help="fondo del ícono (por defecto blanco)")
    args = parser.parse_args()

    color = hex_color(args.color)
    fondo = hex_color(args.fondo)
    logo = Image.open(args.logo).convert("RGBA")
    out = HERE / args.carpeta
    res = out / "res"
    for folder in ("mipmap-xxxhdpi", "drawable-xhdpi", "drawable-nodpi", "values"):
        (res / folder).mkdir(parents=True, exist_ok=True)

    # el ícono: el logo centrado en el área segura, sobre transparente (el fondo va en colors.xml)
    icon = Image.new("RGBA", (ICON, ICON), (0, 0, 0, 0))
    small = fit(logo, ICON_SAFE)
    icon.alpha_composite(small, ((ICON - small.width) // 2, (ICON - small.height) // 2))
    icon.save(res / "mipmap-xxxhdpi" / "ic_launcher_foreground.png")

    # el logo grande de la entrada de la app y del menú lateral
    fit(logo, LOGO).save(res / "drawable-nodpi" / "marca.png")

    # el banner de la TV: el color de la marca, el logo a la izquierda y el nombre
    banner = Image.new("RGBA", BANNER, color + (255,))
    mark = fit(logo, 220)
    banner.alpha_composite(mark, (48, (BANNER[1] - mark.height) // 2))
    draw = ImageDraw.Draw(banner)
    ink = (20, 20, 20) if light(color) else (255, 255, 255)
    size = 56
    left = 48 + mark.width + 32
    while size > 22:
        font = ImageFont.truetype(FONT, size)
        if draw.textlength(args.nombre, font=font) <= BANNER[0] - left - 32:
            break
        size -= 2
    font = ImageFont.truetype(FONT, size)
    box = draw.textbbox((0, 0), args.nombre, font=font)
    draw.text((left, (BANNER[1] - (box[3] - box[1])) // 2 - box[1]), args.nombre, font=font, fill=ink)
    banner.convert("RGB").save(res / "drawable-xhdpi" / "banner.png")

    (res / "values" / "colors.xml").write_text(
        '<?xml version="1.0" encoding="utf-8"?>\n<resources>\n'
        f'    <color name="ic_launcher_background">#{"%02X%02X%02X" % fondo}</color>\n'
        "</resources>\n",
        encoding="utf-8",
    )
    (out / "negocio.properties").write_text(
        "# La copia de TK-Music para este negocio. Se compila con TK_NEGOCIO="
        f"{args.carpeta}\n"
        f"nombre={args.nombre}\n"
        f"color=#{'%02X%02X%02X' % color}\n",
        encoding="utf-8",
    )
    print(f"Listo: android/negocios/{args.carpeta}")


if __name__ == "__main__":
    main()

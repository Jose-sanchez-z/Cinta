"""Run from the repository root with CairoSVG installed."""
from pathlib import Path
import cairosvg

root = Path("app/src/main")
res = root / "res"
parts = [
    ("#22D3EE", "M67 32H38Q26 32 26 44V61Q26 73 38 73H59V66H38Q33 66 33 61V44Q33 39 38 39H67Z"),
    ("#B9F6FF", "M42 46Q42 43 45 44.5L57 51Q60 52.5 57 54L45 61Q42 62.5 42 59Z"),
    ("#818CF8", "M64 32H73Q82 32 82 41V77Q82 80 79 78L73 73L67 78Q64 80 64 77Z"),
]
ns = 'xmlns:android="http://schemas.android.com/apk/res/android"'
svg = '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108"><rect width="108" height="108" fill="#0A0B0F"/>'
svg += ''.join(f'<path fill="{c}" d="{p}"/>' for c,p in parts) + '</svg>'
(root/'assets/icon-master.svg').write_text(svg)
(res/'drawable/ic_launcher_background.xml').write_text(f'<shape {ns}><solid android:color="#0A0B0F"/></shape>')
for layer in ('foreground','monochrome'):
    vector = f'<vector {ns} android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">\n'
    for color,path in parts:
        if layer == 'monochrome':
            color = '#FFFFFF'
        vector += f'    <path android:fillColor="{color}" android:pathData="{path}"/>\n'
    (res/f'drawable/ic_launcher_{layer}.xml').write_text(vector+'</vector>')
for suffix in ('','_round'):
    for api in (26,33):
        folder = res/f'mipmap-anydpi-v{api}'
        folder.mkdir(exist_ok=True)
        xml = f'<adaptive-icon {ns}>\n'
        for layer in ['background','foreground'] + (['monochrome'] if api==33 else []):
            xml += f'    <{layer} android:drawable="@drawable/ic_launcher_{layer}"/>\n'
        (folder/f'ic_launcher{suffix}.xml').write_text(xml+'</adaptive-icon>')
    for density,size in zip(['mdpi','hdpi','xhdpi','xxhdpi','xxxhdpi','store'],[48,72,96,144,192,512]):
        folder = res/f'mipmap-{density}' if size!=512 else Path("tools")
        folder.mkdir(exist_ok=True)
        image = svg.replace('0 0 108 108','14 14 80 80').replace('<rect width="108" height="108"',f'<rect x="14" y="14" width="80" height="80" rx="{40 if suffix else 18}"')
        if size==512:
            if suffix: continue
            image = image.replace('rx="18"', 'rx="0"')
        cairosvg.svg2png(bytestring=image.encode(),output_width=size,output_height=size,write_to=str(folder/f'ic_launcher{suffix}.png'))

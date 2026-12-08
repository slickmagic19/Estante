"""Build a seeded Estante library covering every format and every encoding.

Run from the repository root:  python tools/seed_demo_library.py
The result lands in .demo-data/ and is used by the visual verification pass.
"""

import json
import os
import struct
import uuid
import zipfile
from datetime import datetime, timezone

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DATA = os.path.join(ROOT, ".demo-data")
BOOKS = os.path.join(DATA, "books")


def now():
    return datetime.now(timezone.utc).astimezone().isoformat()


def reset():
    if os.path.isdir(DATA):
        import shutil

        shutil.rmtree(DATA)
    os.makedirs(BOOKS, exist_ok=True)


def write(path, data):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as handle:
        handle.write(data)


# ---------------------------------------------------------------- EPUB (UTF-8)

CONTAINER = """<?xml version="1.0"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles><rootfile full-path="OEBPS/content.opf"
    media-type="application/oebps-package+xml"/></rootfiles>
</container>"""


def xml_escape(text):
    return (
        text.replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace('"', "&quot;")
    )


def opf(title, author, chapters, images=()):
    items = "\n".join(
        f'    <item id="{cid}" href="{cid}.xhtml" media-type="application/xhtml+xml"/>'
        for cid in chapters
    )
    img_items = "\n".join(
        f'    <item id="{iid}" href="Images/{iid}.png" media-type="image/png"/>'
        for iid in images
    )
    spine = "\n".join(f'    <itemref idref="{cid}"/>' for cid in chapters)
    return f"""<?xml version="1.0" encoding="utf-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="bookid">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="bookid">urn:uuid:{uuid.uuid4()}</dc:identifier>
    <dc:title>{xml_escape(title)}</dc:title>
    <dc:creator>{xml_escape(author)}</dc:creator>
    <dc:language>en</dc:language>
    <meta property="dcterms:modified">2024-01-01T00:00:00Z</meta>
  </metadata>
  <manifest>
{items}
{img_items}
  </manifest>
  <spine>
{spine}
  </spine>
</package>"""


def xhtml(title, body):
    return f"""<?xml version="1.0" encoding="utf-8"?>
<html xmlns="http://www.w3.org/1999/xhtml"><head><title>{title}</title></head>
<body>{body}</body></html>"""


def tiny_png():
    """A 1x1 PNG, enough to prove illustrations are carried through."""
    import binascii

    def chunk(kind, data):
        payload = kind + data
        return (
            struct.pack(">I", len(data))
            + payload
            + struct.pack(">I", binascii.crc32(payload) & 0xFFFFFFFF)
        )

    header = struct.pack(">IIBBBBB", 1, 1, 8, 2, 0, 0, 0)
    raw = b"\x00\x40\x60\x80"
    return (
        b"\x89PNG\r\n\x1a\n"
        + chunk(b"IHDR", header)
        + chunk(b"IDAT", __import__("zlib").compress(raw))
        + chunk(b"IEND", b"")
    )


def make_epub(path, title, author, chapters):
    """chapters: list of (id, title, body_html)"""
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with zipfile.ZipFile(path, "w") as archive:
        archive.writestr("mimetype", "application/epub+zip", zipfile.ZIP_STORED)
        archive.writestr("META-INF/container.xml", CONTAINER)
        ids = [cid for cid, _, _ in chapters]
        archive.writestr("OEBPS/content.opf", opf(title, author, ids, ["art"]))
        for cid, ctitle, body in chapters:
            archive.writestr(f"OEBPS/{cid}.xhtml", xhtml(ctitle, body))
        archive.writestr("OEBPS/Images/art.png", tiny_png())


# ------------------------------------------------------------------- fixtures

epub_chapters = [
    (
        "ch1",
        "The Indented Letter",
        "<h1>The Indented Letter</h1>"
        "<p>Ordinary prose runs on and on, wrapping where the page ends and "
        "never minding where the author's line breaks were.</p>"
        "<p>The letter arrived on a Tuesday.<br/>It was not expected.<br/>"
        "It was not welcome either.</p>"
        "<pre>    Dear Sir,\n\n        I write regarding the matter\n"
        "        of the missing ledger.\n\n    Yours, &amp;c.</pre>"
        "<p>Never again.</p><p>Never again.</p>"
        "<blockquote>“A quoted passage, set apart from the running text.”</blockquote>"
        "<p>And then there was the illustration:</p>"
        '<p><img src="Images/art.png" alt="A small square of colour"/></p>',
    ),
    (
        "ch2",
        "Bare Text",
        "<h1>Bare Text</h1>"
        "<p>Some chapters are nothing but a wall of text with no block "
        "elements at all.</p>"
        "<p>This one has paragraphs, but the next has none.</p>",
    ),
    ("ch3", "Loose", "Just a sentence with no paragraph tag around it."),
]

make_epub(
    os.path.join(BOOKS, "epub-sample.epub"),
    "Formats & Fidelity",
    "Ada Lovelace",
    epub_chapters,
)

# ------------------------------------------------------- TXT (windows-1252)

txt_western = (
    "Café au lait\r\n"
    "A short note on accents.\r\n"
    "\r\n"
    "The résumé was naïve about its own façade — or so the chargé "
    "d’affaires claimed.\r\n"
    "\r\n"
    "    This line is indented on purpose.\r\n"
    "    So is this one.\r\n"
    "\r\n"
    "Name      Value\r\n"
    "Alpha     1\r\n"
    "Beta      2\r\n"
)
write(os.path.join(BOOKS, "txt-western.txt"), txt_western.encode("cp1252"))

# --------------------------------------------------------- TXT (UTF-16 LE)

txt_cyrillic = (
    "Глава первая\r\n"
    "\r\n"
    "Привет, мир. Это текст в кодировке UTF-16, и он должен открыться "
    "без единого потерянного символа.\r\n"
    "\r\n"
    "Вторая строка для проверки переноса.\r\n"
)
write(
    os.path.join(BOOKS, "txt-utf16.txt"),
    b"\xff\xfe" + txt_cyrillic.encode("utf-16-le"),
)

# --------------------------------------------------------- FB2 (windows-1251)

fb2 = """<?xml version="1.0" encoding="windows-1251"?>
<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
  <description><title-info>
    <book-title>Проверка кодировки</book-title>
    <author><first-name>Лев</first-name><last-name>Толстой</last-name></author>
  </title-info></description>
  <body>
    <section>
      <title><p>Часть первая</p></title>
      <p>Вступление к части.</p>
      <section>
        <title><p>Глава первая</p></title>
        <epigraph><p>Краткое изречение.</p></epigraph>
        <p>Обычный текст главы.</p>
        <poem><stanza><v>Строка стихотворения.</v></stanza></poem>
      </section>
      <section>
        <title><p>Глава вторая</p></title>
        <p>Ещё одна глава.</p>
      </section>
    </section>
  </body>
</FictionBook>"""
write(os.path.join(BOOKS, "fb2-cyrillic.fb2"), fb2.encode("cp1251"))

# --------------------------------------------------------------- PDF (real)

def make_pdf(path, lines):
    """A minimal but valid single-page PDF with real text."""
    content = "BT /F1 20 Tf 60 720 Td 24 TL\n" + "".join(
        f"({line}) Tj T*\n" for line in lines
    ) + "ET"
    objects = [
        "<</Type/Catalog/Pages 2 0 R>>",
        "<</Type/Pages/Kids[3 0 R]/Count 1>>",
        "<</Type/Page/Parent 2 0 R/MediaBox[0 0 612 792]/Contents 4 0 R"
        "/Resources<</Font<</F1 5 0 R>>>>>>",
        f"<</Length {len(content)}>>stream\n{content}\nendstream",
        "<</Type/Font/Subtype/Type1/BaseFont/Helvetica>>",
    ]
    out = "%PDF-1.4\n"
    offsets = []
    for index, obj in enumerate(objects):
        offsets.append(len(out))
        out += f"{index + 1} 0 obj\n{obj}\nendobj\n"
    xref = len(out)
    out += f"xref\n0 {len(objects) + 1}\n0000000000 65535 f \n"
    for offset in offsets:
        out += f"{offset:010} 00000 n \n"
    out += (
        f"trailer\n<</Size {len(objects) + 1}/Root 1 0 R>>\n"
        f"startxref\n{xref}\n%%EOF"
    )
    write(path, out.encode("latin-1"))


make_pdf(
    os.path.join(BOOKS, "pdf-sample.pdf"),
    ["Estante PDF Sample", "Line two of the page.", "Line three, still readable."],
)

# ------------------------------------------- a PDF wearing an EPUB extension

make_pdf(
    os.path.join(BOOKS, "mislabelled.epub"),
    ["This file claims to be an EPUB.", "Its bytes say PDF."],
)

# ------------------------------------------------------- library.json wiring

def entry(title, author, fmt, filename, progress=0.0, favorite=False, pages=0):
    return {
        "id": str(uuid.uuid4()),
        "title": title,
        "author": author,
        "format": fmt,
        "file_path": os.path.join(BOOKS, filename),
        "cover_path": None,
        "added_at": now(),
        "last_read_at": now() if progress > 0 else None,
        "progress": progress,
        "favorite": favorite,
        "tags": [],
        "page_count": pages,
        "current_page": 0,
    }


library = {
    "books": [
        entry("Formats & Fidelity", "Ada Lovelace", "EPUB", "epub-sample.epub", 0.0, True, 3),
        entry("Café au lait", "Anon", "TXT", "txt-western.txt", 0.35, False, 1),
        entry("Проверка кодировки", "Лев Толстой", "TXT", "txt-utf16.txt", 0.0, False, 1),
        entry("Проверка кодировки", "Лев Толстой", "FB2", "fb2-cyrillic.fb2", 0.0, False, 3),
        entry("PDF Sample", "Anon", "PDF", "pdf-sample.pdf", 0.0, False, 1),
        entry("Mislabelled", "Anon", "EPUB", "mislabelled.epub", 0.0, False, 1),
    ]
}
write(os.path.join(DATA, "library.json"), json.dumps(library, indent=2).encode())

config = {
    "theme": "Dark",
    "reader": {
        "font_size": 20.0,
        "line_height": 1.7,
        "theme": "Sepia",
        "font": "Serif",
        "justify": False,
        "page_width": "Standard",
    },
    "zlib_domain": "https://z-library.sk",
    "zlib_email": "",
    "zlib_password": "",
    "download_dir": os.path.join(DATA, "downloads"),
    "last_book_id": None,
}
write(os.path.join(DATA, "config.json"), json.dumps(config, indent=2).encode())

print(f"seeded {len(library['books'])} books in {DATA}")

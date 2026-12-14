import struct
import sys
from pathlib import Path


def main():
    source, destination = map(Path, sys.argv[1:])
    from PIL import Image

    from io import BytesIO

    sizes = [16, 24, 32, 48, 64, 128, 256]
    images = []
    with Image.open(source) as source_image:
        image = source_image.convert("RGBA")
        for size in sizes:
            frame = BytesIO()
            image.resize((size, size), Image.Resampling.LANCZOS).save(frame, "PNG")
            images.append(frame.getvalue())
    cursor = 6 + 16 * len(images)
    directory = bytearray(struct.pack("<HHH", 0, 1, len(images)))
    for size, data in zip(sizes, images):
        directory += struct.pack("<BBBBHHII", size % 256, size % 256, 0, 0, 1, 32, len(data), cursor)
        cursor += len(data)
    destination.write_bytes(bytes(directory) + b"".join(images))


if __name__ == "__main__":
    main()

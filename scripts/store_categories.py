#!/usr/bin/env python3
"""Builds lawnchair/assets/smartdock/store_categories, the offline table behind the dock's categories.

Input: the CSV archives of https://github.com/gauthamp10/Google-Playstore-Dataset (MIT license).
Output, all big-endian: one line with the store categories separated by '|', the number of apps as an int, their
FNV-1a package name hashes as sorted unsigned ints, and one category index byte per app in the same order.

Usage: store_categories.py OUTPUT PART.csv.tar.gz...
"""

import csv
import io
import struct
import sys
import tarfile

MIN_INSTALLS = 50_000
# Games usually say themselves that they are games.
MIN_GAME_INSTALLS = 1_000_000
APP_CATEGORIES = [
    'Art & Design', 'Auto & Vehicles', 'Beauty', 'Books & Reference', 'Business', 'Comics', 'Communication', 'Dating',
    'Education', 'Entertainment', 'Events', 'Finance', 'Food & Drink', 'Health & Fitness', 'House & Home',
    'Libraries & Demo', 'Lifestyle', 'Maps & Navigation', 'Medical', 'Music & Audio', 'News & Magazines', 'Parenting',
    'Personalization', 'Photography', 'Productivity', 'Shopping', 'Social', 'Sports', 'Tools', 'Travel & Local',
    'Video Players & Editors', 'Weather',
]
CATEGORIES = APP_CATEGORIES + ['Game']


def fnv1a(text):
    value = 0x811C9DC5
    for byte in text.encode():
        value = ((value ^ byte) * 0x01000193) & 0xFFFFFFFF
    return value


def rows(archives):
    # Only the first part has a header.
    header = None
    for archive in archives:
        with tarfile.open(archive) as tar:
            for member in filter(tarfile.TarInfo.isfile, tar):
                reader = csv.reader(io.TextIOWrapper(tar.extractfile(member), 'utf8', errors='replace'))
                header = header or next(reader)
                yield from (dict(zip(header, row)) for row in reader)


def main(output, archives):
    csv.field_size_limit(10**9)
    apps = {}
    for row in rows(archives):
        try:
            installs = int(float(row['Maximum Installs'] or 0))
        except (KeyError, ValueError):
            continue
        category = row['Category'] if row['Category'] in APP_CATEGORIES else 'Game'
        if installs >= (MIN_GAME_INSTALLS if category == 'Game' else MIN_INSTALLS):
            key = fnv1a(row['App Id'])
            if installs > apps.get(key, (0,))[0]:
                apps[key] = (installs, CATEGORIES.index(category))
    keys = sorted(apps)
    with open(output, 'wb') as out:
        out.write(('|'.join(CATEGORIES) + '\n').encode())
        out.write(struct.pack('>I', len(keys)))
        out.write(struct.pack(f'>{len(keys)}I', *keys))
        out.write(bytes(apps[key][1] for key in keys))
    print(f'{len(keys)} apps')


if __name__ == '__main__':
    main(sys.argv[1], sys.argv[2:])

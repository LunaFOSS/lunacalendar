"""Rebuild the offline holiday data. Run from a venv using tools/holidays-requirements.txt."""

from collections import defaultdict
from datetime import date
import gzip
from importlib.metadata import distribution
from pathlib import Path
import re
import unicodedata

import holidays

FIRST_YEAR, LAST_YEAR = 2020, 2040
ASSETS = Path(__file__).resolve().parents[1] / "app/src/main/assets"
OUTPUT = ASSETS / "holidays"


def region_key(country, subdivision):
    if not subdivision:
        return country
    # A few subdivisions are named rather than assigned ISO codes.
    ascii_name = unicodedata.normalize("NFKD", subdivision).encode("ascii", "ignore").decode()
    suffix = re.sub(r"[^A-Z0-9]+", "_", ascii_name.upper()).strip("_")
    assert suffix and len(suffix) <= 32
    return f"{country}-{suffix}"


def region_label(base, subdivision):
    if not subdivision:
        return ""
    aliases = [k for k, v in base.subdivisions_aliases.items() if v == subdivision]
    return next((label for label in aliases if len(label) > 3 or not label.isupper()),
                aliases[0] if aliases else subdivision)


def generate_region(country, base, subdivision):
    entries = defaultdict(set)
    # Generate separately to preserve category membership. Include adjacent
    # years for observed holidays that move across New Year's Day.
    for category in base.supported_categories:
        assert re.fullmatch("[a-z_]+", category)
        calendar = holidays.country_holidays(
            country, subdiv=subdivision, categories=category, observed=True, expand=False,
            years=range(FIRST_YEAR - 1, LAST_YEAR + 2), language="en_US",
        )
        for day in calendar:
            if FIRST_YEAR <= day.year <= LAST_YEAR:
                for title in calendar.get_list(day):
                    title = " ".join(title.split())
                    assert title
                    entries[day, title].add(category)
    return entries


def main():
    OUTPUT.mkdir(parents=True, exist_ok=True)
    dates = bytearray()
    index = [f"{FIRST_YEAR}\t{LAST_YEAR}\t{holidays.__version__}\n"]
    keys, countries, categories = set(), set(), set()
    total = 0
    for country, regions in sorted(holidays.list_supported_countries(include_aliases=False).items()):
        base = holidays.country_holidays(country)
        for subdivision in [None, *sorted(regions)]:
            key = region_key(country, subdivision)
            label = region_label(base, subdivision)
            assert key not in keys and not re.search(r"[\t\r\n]", label)
            entries = generate_region(country, base, subdivision)
            if not entries:
                print(f"No dates for {key}")
                continue
            if key == "US":
                assert "public" in entries[date(2027, 12, 25), "Christmas Day"]
                assert "public" in entries[date(2027, 12, 24), "Christmas Day (observed)"]
            keys.add(key)
            countries.add(country)
            available = set().union(*entries.values())
            categories.update(available)
            # Independently compressed TSV members let Android read just the chosen regions.
            rows = "".join(f"{day}\t{','.join(sorted(tags))}\t{title}\n"
                           for (day, title), tags in sorted(entries.items()))
            member = gzip.compress(rows.encode(), compresslevel=9, mtime=0)
            spans = []
            for category in sorted(available):
                years = [day.year for (day, _), tags in entries.items() if category in tags]
                spans.append(f"{category}:{min(years)}:{max(years)}")
            index.append(f"{key}\t{label}\t{','.join(spans)}\t{len(dates)}\t{len(member)}\n")
            dates.extend(member)
            total += len(entries)

    assert len(countries) > 200 and len(keys) > 800
    (OUTPUT / "index.tsv").write_text("".join(index), encoding="utf-8", newline="\n")
    (OUTPUT / "dates.hdb").write_bytes(dates)
    package = distribution("holidays")
    license_path = next(f for f in package.files if str(f).endswith(".dist-info/licenses/LICENSE"))
    (ASSETS / "licenses/Holidays-MIT.txt").write_bytes(package.locate_file(license_path).read_bytes())
    print(f"{len(countries)} countries, {len(keys)} calendars, {len(categories)} categories, "
          f"{total:,} dates and names, {len(dates):,} compressed bytes")


if __name__ == "__main__":
    main()

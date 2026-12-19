"""Package a GitHub Pages browser profile, without any Android association."""
import argparse
from pathlib import Path
import shutil

ROOT = Path(__file__).resolve().parent


def prepare(output):
    output.mkdir(parents=False, exist_ok=False)
    (output / ".nojekyll").touch(exist_ok=False)
    creator = output / "creator"
    creator.mkdir()
    html = (ROOT / "creator.html").read_text(encoding="utf-8")
    if html.count('src="/page.mjs"') != 1:
        raise ValueError("Unexpected browser module reference")
    (creator / "index.html").write_text(
        html.replace('src="/page.mjs"', 'src="./page.mjs"'), encoding="utf-8",
    )
    for name in ("page.mjs", "profile.mjs"):
        shutil.copyfile(ROOT / name, creator / name)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output_directory", type=Path)
    args = parser.parse_args()
    prepare(args.output_directory)


if __name__ == "__main__":
    main()

"""
Assembles the Jekyll source of the documentation site from README.md and docs/.

The Markdown files stay untouched in the repository (they have to render nicely on GitHub, too),
so the front matter that Just the Docs needs for navigation is added to copies in a staging directory.
Links between the pages are rewritten to the site URLs, links to any other file of the repository
point to GitHub. Links to files that don't exist fail the build.

Usage: build-site.py [STAGING_DIR]   (default: .github/pages/_stage)
"""
import posixpath
import re
import shutil
import sys
from pathlib import Path

PAGES_DIR = Path(__file__).resolve().parent
REPO_ROOT = PAGES_DIR.parents[1]
GITHUB = "https://github.com/MediaMarktSaturn/technolinator"
BRANCH = "main"

# Navigation, mirrors the "Documentation" section of the README
HOME = {"file": "README.md", "title": "Home", "order": 1}
TOP_LEVEL = [
    {"file": "docs/Getting_Started.md", "title": "Getting started", "order": 2},
]
GROUPS = [
    {
        "title": "Using Technolinator",
        "slug": "using",
        "order": 3,
        "description": "How to tune the analysis of your repositories.",
        "pages": [
            ("docs/Repository_Config.md", "Repository configuration",
             "tune or disable the analysis per repository with `.github/technolinator.yml`"),
        ],
    },
    {
        "title": "Operating Technolinator",
        "slug": "operating",
        "order": 4,
        "description": "Everything needed to run Technolinator for your organization.",
        "pages": [
            ("docs/Runtime_Config.md", "Runtime configuration",
             "all parameters of the application and its observability"),
            ("docs/Analysis.md", "Analysis",
             "trigger an analysis manually and how failed analyses are reported to the repositories"),
            ("docs/Deployment_Config.md", "Deployment configuration",
             "Helm release and ingress examples for running it on Kubernetes"),
            ("docs/Dependency-Track_Access.md", "Dependency-Track access",
             "API key, team permissions and what each of them is needed for"),
            ("docs/Housekeeping.md", "Housekeeping",
             "automatic and manual cleanup of Dependency-Track projects"),
            ("docs/Adoption.md", "Adopting to your needs",
             "derived container images for private artifact repositories and other customization"),
        ],
    },
    {
        "title": "Maintaining Technolinator",
        "slug": "maintaining",
        "order": 5,
        "description": "For those who work on Technolinator itself.",
        "pages": [
            ("docs/Roadmap.md", "Roadmap",
             "planned work that is blocked or not started yet"),
            ("docs/Project_Structure.md", "Project structure",
             "how the processing of events works internally"),
            ("docs/Contribution.md", "Contribution",
             "requirements and tools for developing Technolinator"),
        ],
    },
]

# Shown below the headline of the landing page, the tag and date are filled in by footer_custom.html
LATEST_RELEASE = f"""<div class="technolinator-latest-release">
  <a id="latest-release" class="btn btn-green" href="{GITHUB}/releases/latest">Latest release</a>
  <span id="latest-release-date" class="text-grey-dk-000 fs-2"></span>
</div>

"""

# Table of contents below the headline of longer pages, kramdown fills it from the headings
TOC = """{: .no_toc }

<details open markdown="block">
  <summary>
    On this page
  </summary>
  {: .text-delta }
1. TOC
{:toc}
</details>

"""
TOC_MIN_SECTIONS = 3

LINK_RE = re.compile(r'(\]\()([^)\s]+)((?:\s+"[^"]*")?\))')
INLINE_CODE_RE = re.compile(r'(`[^`]*`)')
FENCE_RE = re.compile(r'^\s*(```|~~~)')
EXTERNAL_RE = re.compile(r'^([a-zA-Z][a-zA-Z0-9+.-]*:|//)')
ALERT_RE = re.compile(r'^(\s*)>\s*\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION)\]\s*$')
SECTION_RE = re.compile(r'^## ')


def convert_alerts(text: str) -> str:
    """
    Turns GitHub alerts (`> [!NOTE]` as first line of a blockquote) into the callouts of the theme,
    which kramdown styles via a block IAL in front of the blockquote, see `callouts` in _config.yml.
    """
    out = []
    in_fence = False
    for line in text.splitlines():
        if FENCE_RE.match(line):
            in_fence = not in_fence
        match = None if in_fence else ALERT_RE.match(line)
        if not match:
            out.append(line)
            continue
        indent, kind = match.groups()
        if out and out[-1].strip():
            out.append("")  # an IAL needs to start a block
        out.append(f"{indent}{{: .{kind.lower()} }}")
    return "\n".join(out) + "\n"


def count_sections(text: str) -> int:
    count = 0
    in_fence = False
    for line in text.splitlines():
        if FENCE_RE.match(line):
            in_fence = not in_fence
        elif not in_fence and SECTION_RE.match(line):
            count += 1
    return count


def slug_of(md_file: str) -> str:
    return Path(md_file).stem.lower().replace("_", "-")


def site_dir_of(md_file: str) -> str:
    """Directory of the generated page below the site root, '.' for the home page."""
    return "." if md_file == HOME["file"] else f"docs/{slug_of(md_file)}"


def front_matter(entries: dict) -> str:
    lines = ["---"]
    for key, value in entries.items():
        if isinstance(value, bool):
            value = "true" if value else "false"
        elif isinstance(value, str):
            value = '"' + value.replace('"', '\\"') + '"'
        lines.append(f"{key}: {value}")
    lines.append("---")
    return "\n".join(lines) + "\n\n"


class Rewriter:
    def __init__(self, page_files: set):
        self.page_files = page_files

    def rewrite(self, text: str, source: str) -> str:
        out = []
        in_fence = False
        for line in text.splitlines():
            if FENCE_RE.match(line):
                in_fence = not in_fence
                out.append(line)
                continue
            if in_fence:
                out.append(line)
                continue
            parts = INLINE_CODE_RE.split(line)
            for i in range(0, len(parts), 2):  # odd parts are inline code
                parts[i] = LINK_RE.sub(lambda m: self._link(m, source), parts[i])
            out.append("".join(parts))
        return "\n".join(out) + "\n"

    def _link(self, match, source: str) -> str:
        prefix, target, suffix = match.groups()
        if target.startswith("#") or EXTERNAL_RE.match(target):
            return match.group(0)

        path, _, fragment = target.partition("#")
        if path.startswith("/"):
            repo_path = posixpath.normpath(path.lstrip("/"))
        else:
            repo_path = posixpath.normpath(posixpath.join(posixpath.dirname(source), path))
        anchor = f"#{fragment}" if fragment else ""
        page_dir = site_dir_of(source)

        if repo_path in self.page_files:
            relative = posixpath.relpath(site_dir_of(repo_path), page_dir)
            return f"{prefix}{relative}/{anchor}{suffix}"

        if repo_path.startswith("docs/img/"):
            return f"{prefix}{posixpath.relpath(repo_path, page_dir)}{anchor}{suffix}"

        file = REPO_ROOT / repo_path
        if not file.exists():
            raise SystemExit(f"{source}: broken link '{target}' ({repo_path} doesn't exist)")
        kind = "tree" if file.is_dir() else "blob"
        return f"{prefix}{GITHUB}/{kind}/{BRANCH}/{repo_path}{anchor}{suffix}"


def write_page(stage: Path, rewriter: Rewriter, md_file: str, meta: dict) -> None:
    body = rewriter.rewrite((REPO_ROOT / md_file).read_text(encoding="utf-8"), md_file)
    body = convert_alerts(body)
    headline, separator, rest = body.partition("\n")
    if not headline.startswith("# "):
        raise SystemExit(f"{md_file} is expected to start with a headline")
    if md_file == HOME["file"]:
        body = headline + separator + "\n" + LATEST_RELEASE + rest.lstrip("\n")
    elif count_sections(body) >= TOC_MIN_SECTIONS:
        body = headline + separator + TOC + rest.lstrip("\n")
    target = stage / md_file
    target.parent.mkdir(parents=True, exist_ok=True)
    meta = {
        "layout": "default",
        **meta,
        "permalink": "/" if md_file == HOME["file"] else f"/docs/{slug_of(md_file)}/",
        "edit_path": md_file,
        # the documents contain {{ }} and {% %} in their examples that must not be interpreted as Liquid
        "render_with_liquid": False,
    }
    target.write_text(front_matter(meta) + body, encoding="utf-8")


def write_group_page(stage: Path, group: dict) -> None:
    lines = [f"# {group['title']}", "", group["description"], ""]
    for md_file, title, description in group["pages"]:
        lines.append(f"* [{title}](../docs/{slug_of(md_file)}/): {description}")
    meta = {
        "title": group["title"],
        "layout": "default",
        "nav_order": group["order"],
        "has_children": True,
        "has_toc": False,
        "permalink": f"/{group['slug']}/",
    }
    (stage / f"{group['slug']}.md").write_text(front_matter(meta) + "\n".join(lines) + "\n", encoding="utf-8")


def main() -> None:
    stage = Path(sys.argv[1]).resolve() if len(sys.argv) > 1 else PAGES_DIR / "_stage"
    if stage.exists():
        shutil.rmtree(stage)
    stage.mkdir(parents=True)

    # site skeleton: configuration, theme customization, assets
    for name in ("_config.yml", "Gemfile", "Gemfile.lock"):
        if (PAGES_DIR / name).exists():
            shutil.copy(PAGES_DIR / name, stage / name)
    for name in ("_includes", "_sass", "assets"):
        shutil.copytree(PAGES_DIR / name, stage / name)
    shutil.copytree(REPO_ROOT / "docs" / "img", stage / "docs" / "img")

    pages = [HOME["file"]] + [p["file"] for p in TOP_LEVEL]
    pages += [md for group in GROUPS for md, _, _ in group["pages"]]
    on_disk = {f"docs/{p.name}" for p in (REPO_ROOT / "docs").glob("*.md")} | {"README.md"}
    if set(pages) != on_disk:
        raise SystemExit(
            "navigation in build-site.py and the Markdown files differ, "
            f"missing in navigation: {sorted(on_disk - set(pages))}, "
            f"not existing: {sorted(set(pages) - on_disk)}"
        )
    rewriter = Rewriter(set(pages))

    write_page(stage, rewriter, HOME["file"], {"title": HOME["title"], "nav_order": HOME["order"]})
    for page in TOP_LEVEL:
        write_page(stage, rewriter, page["file"], {"title": page["title"], "nav_order": page["order"]})
    for group in GROUPS:
        write_group_page(stage, group)
        for index, (md_file, title, _) in enumerate(group["pages"], start=1):
            write_page(stage, rewriter, md_file,
                       {"title": title, "parent": group["title"], "nav_order": index})

    print(f"Site source assembled in {stage}")


if __name__ == "__main__":
    main()

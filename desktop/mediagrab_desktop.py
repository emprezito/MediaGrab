"""MediaGrab Desktop 2.x - clean consumer UI (CustomTkinter).

Reuses the tested core from mediagrab.py (DPAPI sessions, account matching,
gallery-dl discovery, QueueLogger, AccountsDialog) but presents the same
consumer flow as the Android app: paste a link -> platform detected ->
preview appears automatically -> Download. No log panes, no engine chatter:
progress bars and file details only.
"""
import io
import json
import queue
import re
import shutil
import subprocess
import sys
import threading
import time
import urllib.request
import webbrowser
from dataclasses import dataclass, field
from datetime import datetime
from pathlib import Path
from tkinter import filedialog, StringVar
from urllib.parse import urlparse

import customtkinter as ctk
from PIL import Image, ImageOps

import mediagrab as core

BLUE = "#0B5FFF"
FONT = "Segoe UI"
APP_VERSION = "2.3.5"

# --- App-update popup config (GitHub Releases) ---
# TO ENABLE: create a public GitHub repo, set OWNER below, and for each release
# tag v<version> (e.g. v2.3.0) with the packaged zip/exe as a release asset.
# Until OWNER is set the checker stays dormant. Bump APP_VERSION (and the
# Android versionName) together for each release.
GITHUB_OWNER = "emprezito"
GITHUB_REPO = "mediagrab"

# ---------------------------------------------------------------- platform ---
PLATFORMS = [
    # (domains, label, monogram, chip fg (light,dark), text (light,dark))
    (("youtube.com", "youtu.be", "youtube-nocookie.com"), "YouTube", "YT", ("#FDECEC", "#402020"), ("#D32F2F", "#FF8A80")),
    (("tiktok.com",), "TikTok", "TT", ("#EDEDF2", "#26262E"), ("#111111", "#F2F2F7")),
    (("instagram.com",), "Instagram", "IG", ("#FDE8F1", "#3A2230"), ("#C2185B", "#FF8FB8")),
    (("x.com", "twitter.com"), "X", "X", ("#EDEDF2", "#26262E"), ("#111111", "#F2F2F7")),
    (("facebook.com", "fb.com", "fb.watch"), "Facebook", "f", ("#E3EEFF", "#1E3252"), ("#1565C0", "#82B4FF")),
    (("reddit.com",), "Reddit", "R", ("#FFE8DF", "#40241A"), ("#E64A19", "#FFAB91")),
    (("vimeo.com",), "Vimeo", "V", ("#E0F4FB", "#1A3540"), ("#0277BD", "#81D4FA")),
    (("twitch.tv",), "Twitch", "T", ("#F0E6FF", "#2E2145"), ("#6A1FB5", "#CE93D8")),
]


def detect_platform(raw: str):
    text = (raw or "").strip()
    normalized = text if "://" in text else f"https://{text}"
    try:
        host = (urlparse(normalized).netloc or "").lower().split(":")[0]
    except Exception:
        host = ""
    for domains, label, mono, fg, tc in PLATFORMS:
        if any(host == d or host.endswith("." + d) for d in domains):
            return label, mono, fg, tc
    return "Web link", "W", ("#E8EDF3", "#232A35"), ("#37474F", "#B0BEC5")


def normalize_url(raw: str) -> str:
    text = (raw or "").strip()
    return text if "://" in text else f"https://{text}"


def is_plausible_url(raw: str) -> bool:
    text = (raw or "").strip()
    if not text or " " in text or "\n" in text:
        return False
    host = normalize_url(text).split("://", 1)[-1].split("/")[0]
    return "." in host and len(host) >= 4 and not host.startswith(".") and not host.endswith(".")


def human_size(n) -> str:
    try:
        value = float(n or 0)
    except (TypeError, ValueError):
        return "?"
    for unit in ("B", "KB", "MB", "GB"):
        if value < 1024 or unit == "GB":
            return f"{int(value)} B" if unit == "B" else f"{value:.1f} {unit}"
        value /= 1024
    return "?"


def fmt_duration(sec) -> str:
    try:
        sec = int(sec or 0)
    except (TypeError, ValueError):
        return ""
    if sec <= 0:
        return ""
    h, rem = divmod(sec, 3600)
    m, s = divmod(rem, 60)
    return f"{h}:{m:02d}:{s:02d}" if h else f"{m}:{s:02d}"


def parse_version(text):
    parts = []
    for chunk in re.split(r"[.\-_]", str(text or "")):
        digits = re.search(r"\d+", chunk)
        parts.append(int(digits.group()) if digits else 0)
    return parts or [0]


def is_newer_version(candidate, current):
    a, b = parse_version(candidate), parse_version(current)
    n = max(len(a), len(b))
    a += [0] * (n - len(a))
    b += [0] * (n - len(b))
    return a > b


def referer_origin(url):
    """scheme://host/ of a URL - a safe default Referer for anti-hotlink servers."""
    try:
        p = urlparse(url)
        if p.scheme and p.netloc:
            return f"{p.scheme}://{p.netloc}/"
    except Exception:
        pass
    return ""


def fetch_latest_update():
    """Returns dict(version, url, page, notes) if a newer GitHub release exists, else None.
    Raises on network/HTTP errors so manual checks can report them."""
    if not GITHUB_OWNER:
        return None
    req = urllib.request.Request(
        f"https://api.github.com/repos/{GITHUB_OWNER}/{GITHUB_REPO}/releases/latest",
        headers={"User-Agent": "MediaGrab-Desktop", "Accept": "application/vnd.github+json"},
    )
    with urllib.request.urlopen(req, timeout=10) as resp:
        data = json.loads(resp.read().decode("utf-8"))
    tag = str(data.get("tag_name") or "").strip().lstrip("vV")
    if not tag or not is_newer_version(tag, APP_VERSION):
        return None
    page = data.get("html_url") or ""
    url = ""
    fallback = ""
    for asset in data.get("assets") or []:
        name = str(asset.get("name") or "").lower()
        dl = asset.get("browser_download_url") or ""
        if name.endswith((".zip", ".exe")):
            if not fallback:
                fallback = dl
            if any(k in name for k in ("windows", "desktop", "mediagrab")):
                url = dl
                break
    return {"version": tag, "url": url or fallback or page, "page": page,
            "notes": str(data.get("body") or "")[:500]}


def _update_state_path():
    return core.STORAGE_ROOT / "update_state.json"


def load_dismissed_update():
    try:
        return json.loads(_update_state_path().read_text(encoding="utf-8")).get("dismissed", "")
    except Exception:
        return ""


def save_dismissed_update(version):
    try:
        path = _update_state_path()
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps({"dismissed": version}), encoding="utf-8")
    except OSError:
        pass


def curated_formats(info: dict):
    """Top video resolutions (audio merged when video-only) + top audio-only."""
    raw = [f for f in (info.get("formats") or []) if f.get("format_id")]
    def is_video(f):
        return f.get("height") or (f.get("vcodec") not in (None, "none"))
    def is_audio_only(f):
        return (f.get("acodec") not in (None, "none")) and (f.get("vcodec") in (None, "none"))
    videos = sorted(raw, key=lambda f: ((f.get("height") or 0), (f.get("filesize_approx") or f.get("filesize") or 0)), reverse=True)
    seen, out = set(), []
    for f in videos:
        if not is_video(f):
            continue
        key = (f.get("height"), f.get("ext"))
        if key in seen:
            continue
        seen.add(key)
        label_bits = []
        if f.get("height"):
            label_bits.append(f"{f['height']}p")
        if f.get("format_note"):
            label_bits.append(str(f["format_note"]))
        if f.get("fps"):
            label_bits.append(f"{f['fps']}fps")
        if f.get("ext"):
            label_bits.append(str(f["ext"]).upper())
        selector = f"{f['format_id']}+ba/b" if f.get("acodec") == "none" else str(f["format_id"])
        out.append((" ".join(label_bits) or str(f["format_id"]), selector))
        if len(out) >= 6:
            break
    audios = sorted([f for f in raw if is_audio_only(f)],
                      key=lambda f: (f.get("abr") or 0), reverse=True)[:2]
    for f in audios:
        label = "Audio only"
        if f.get("abr"):
            label += f" {int(f['abr'])}kbps"
        if f.get("ext"):
            label += f" {str(f['ext']).upper()}"
        out.append((label, str(f["format_id"])))
    return out


@dataclass
class Preview:
    title: str
    uploader: str = ""
    duration: int = 0
    thumbnail_url: str = ""
    webpage_url: str = ""
    pil_image: object = None  # PIL.Image or None
    formats: list = field(default_factory=list)  # [(label, selector)]


@dataclass
class Job:
    jid: int
    url: str
    title: str
    mode_label: str
    mode_key: str
    playlist: bool
    format_selector: str = ""
    format_label: str = ""
    referer: str = ""
    thumbnail_url: str = ""
    pil_image: object = None
    state: str = "QUEUED"
    progress: float = None
    error: str = ""
    # UI refs (main thread only)
    frame: object = None
    bar: object = None
    status_label: object = None
    error_label: object = None
    actions: object = None


class MediaGrabDesktop(ctk.CTk):
    def __init__(self):
        super().__init__()
        ctk.set_appearance_mode("System")
        ctk.set_default_color_theme("blue")
        self.title("MediaGrab")
        self.geometry("980x660")
        self.minsize(860, 560)

        self.messages = queue.Queue()
        self.work_queue = queue.Queue()
        self.cancel_event = threading.Event()
        self.jobs = {}
        self._job_seq = 0
        self._preview_token = 0
        self._preview_after_id = None
        self._thumb_img = None
        self.preview = None
        self.format_map = {}  # label -> selector
        self._update_popup_open = False

        self.folder_var = StringVar(value=str(core.DEFAULT_FOLDER))
        self._build_layout()
        self._show_page("home")
        self.after(100, self._poll)
        self._worker = threading.Thread(target=self._worker_loop, daemon=True)
        self._worker.start()
        threading.Thread(target=self._check_updates_startup, daemon=True).start()
        self.protocol("WM_DELETE_WINDOW", self._on_close)

    # ------------------------------------------------------------------ UI ---
    def _build_layout(self):
        self.grid_columnconfigure(1, weight=1)
        self.grid_rowconfigure(0, weight=1)

        sidebar = ctk.CTkFrame(self, width=190, corner_radius=0)
        sidebar.grid(row=0, column=0, sticky="nsew")
        sidebar.grid_propagate(False)
        ctk.CTkLabel(sidebar, text="MediaGrab", font=(FONT, 22, "bold")).pack(padx=16, pady=(18, 2), anchor="w")
        ctk.CTkLabel(sidebar, text="Video & audio saver", font=(FONT, 12)).pack(padx=16, pady=(0, 18), anchor="w")

        self.nav_buttons = {}
        for key, label in [("home", "Home"), ("downloads", "Downloads"), ("library", "Library"),
                           ("accounts", "Accounts"), ("settings", "Settings")]:
            btn = ctk.CTkButton(
                sidebar, text=label, font=(FONT, 15), height=40, corner_radius=12,
                fg_color="transparent", text_color=("gray10", "gray90"), hover_color=("#DCE8FF", "#24344D"),
                command=lambda k=key: self._show_page(k),
            )
            btn.pack(fill="x", padx=12, pady=3)
            self.nav_buttons[key] = btn
        ctk.CTkLabel(sidebar, text=f"MediaGrab Desktop {APP_VERSION}", font=(FONT, 11)).pack(side="bottom", padx=16, pady=14, anchor="w")

        main = ctk.CTkFrame(self, corner_radius=0, fg_color="transparent")
        main.grid(row=0, column=1, sticky="nsew")
        main.grid_rowconfigure(0, weight=1)
        main.grid_columnconfigure(0, weight=1)

        self.pages = {}
        for key in ("home", "downloads", "library", "accounts", "settings"):
            frame = ctk.CTkFrame(main, fg_color="transparent")
            frame.grid(row=0, column=0, sticky="nsew")
            self.pages[key] = frame
        self._build_home(self.pages["home"])
        self._build_downloads(self.pages["downloads"])
        self._build_library(self.pages["library"])
        self._build_accounts(self.pages["accounts"])
        self._build_settings(self.pages["settings"])

    def _show_page(self, key):
        for name, frame in self.pages.items():
            if name == key:
                frame.tkraise()
            # keep others mapped underneath (grid) - tkraise handles visibility
        for name, btn in self.nav_buttons.items():
            if name == key:
                btn.configure(fg_color=BLUE, text_color="white")
            else:
                btn.configure(fg_color="transparent", text_color=("gray10", "gray90"))
        if key == "library":
            self._refresh_library()
        if key == "accounts":
            self._refresh_accounts()

    # ---- Home ----
    def _build_home(self, parent):
        scroll = ctk.CTkScrollableFrame(parent, fg_color="transparent")
        scroll.pack(fill="both", expand=True)
        inner = ctk.CTkFrame(scroll, fg_color="transparent")
        inner.pack(fill="x", padx=26, pady=(22, 10))

        ctk.CTkLabel(inner, text="MediaGrab", font=(FONT, 30, "bold")).pack(anchor="w")
        ctk.CTkLabel(inner, text="Download videos & audio from your favorite sites", font=(FONT, 14)).pack(anchor="w", pady=(0, 16))

        # Link bar: pill with shadow-depth feel (layered frames), entry + blue Paste
        bar_outer = ctk.CTkFrame(inner, fg_color=("#D7DEE8", "#39424F"), corner_radius=32, height=66)
        bar_outer.pack(fill="x")
        bar = ctk.CTkFrame(bar_outer, fg_color=("white", "#232A35"), corner_radius=32, height=62)
        bar.pack(fill="x", padx=2, pady=2)
        bar.grid_columnconfigure(0, weight=1)
        self.url_var = StringVar()
        self.url_var.trace_add("write", self._on_url_changed)
        self.url_entry = ctk.CTkEntry(
            bar, textvariable=self.url_var, border_width=0, fg_color="transparent",
            placeholder_text="Paste a video link…", placeholder_text_color="#6B7280",
            font=(FONT, 15), height=56,
        )
        self.url_entry.grid(row=0, column=0, sticky="ew", padx=(18, 4), pady=3)
        self.clear_btn = ctk.CTkButton(
            bar, text="Clear", width=58, height=38, corner_radius=19, fg_color="transparent",
            text_color=("gray10", "gray90"), command=self._clear_url,
        )
        self.clear_btn.grid(row=0, column=1, padx=(0, 2))
        self.clear_btn.grid_remove()
        ctk.CTkButton(
            bar, text="Paste", width=86, height=42, corner_radius=21, fg_color=BLUE,
            font=(FONT, 14, "bold"), command=self._paste,
        ).grid(row=0, column=2, padx=(2, 10), pady=3)

        # Referer for protected links - always visible (some links 403 before any preview)
        ref_row = ctk.CTkFrame(inner, fg_color="transparent")
        ref_row.pack(fill="x", pady=(10, 0))
        ctk.CTkLabel(ref_row, text="Referer (only for protected links)", font=(FONT, 12)).pack(anchor="w")
        self.referer_var = StringVar(value="")
        self.referer_entry = ctk.CTkEntry(
            ref_row, textvariable=self.referer_var, font=(FONT, 13),
            placeholder_text="https://site.com/", corner_radius=16, height=34,
        )
        self.referer_entry.pack(fill="x", pady=(4, 0))

        # Platform chip (hidden until a plausible link is present)
        self.chip = ctk.CTkFrame(inner, corner_radius=16, height=32)
        self.chip.pack(anchor="w", pady=(10, 0))
        self.chip_icon = ctk.CTkLabel(self.chip, text="", font=(FONT, 13, "bold"), width=24, height=24, corner_radius=12)
        self.chip_icon.pack(side="left", padx=(6, 2), pady=4)
        self.chip_label = ctk.CTkLabel(self.chip, text="", font=(FONT, 13, "bold"))
        self.chip_label.pack(side="left", padx=(2, 10), pady=4)
        self.chip.pack_forget()

        # Loading row
        self.loading_frame = ctk.CTkFrame(inner, fg_color="transparent")
        self.loading_frame.pack(fill="x", pady=(12, 0), anchor="w")
        ctk.CTkLabel(self.loading_frame, text="Getting video details…", font=(FONT, 14)).pack(side="left")
        self.loading_bar = ctk.CTkProgressBar(self.loading_frame, mode="indeterminate", width=220)
        self.loading_bar.pack(side="left", padx=10)
        self.loading_frame.pack_forget()

        # Empty hint
        self.empty_label = ctk.CTkLabel(
            inner, text="Paste a link above — the video preview will appear here.",
            font=(FONT, 14), text_color=("gray45", "gray65"),
        )
        self.empty_label.pack(anchor="center", pady=26)

        # Error card
        self.error_frame = ctk.CTkFrame(inner, fg_color=("#FDECEC", "#402020"), corner_radius=16)
        ctk.CTkLabel(self.error_frame, text="Couldn't load the preview", font=(FONT, 15, "bold")).pack(anchor="w", padx=14, pady=(10, 2))
        self.error_text = ctk.CTkLabel(self.error_frame, text="", font=(FONT, 12), wraplength=640, justify="left")
        self.error_text.pack(anchor="w", padx=14)
        row = ctk.CTkFrame(self.error_frame, fg_color="transparent")
        row.pack(anchor="w", padx=14, pady=10)
        ctk.CTkButton(row, text="Try again", corner_radius=18, command=self._retry_preview).pack(side="left")
        ctk.CTkButton(row, text="Download anyway", corner_radius=18, fg_color="transparent",
                      text_color=("#0B3D91", "#9DBFFF"), command=self._download_anyway).pack(side="left", padx=8)

        # Preview + controls (revealed when a preview is ready)
        self.preview_frame = ctk.CTkFrame(inner, fg_color="transparent")
        self.thumb_label = ctk.CTkLabel(self.preview_frame, text="")
        self.thumb_label.pack(fill="x", pady=(6, 0))
        self.preview_title = ctk.CTkLabel(self.preview_frame, text="", font=(FONT, 17, "bold"), wraplength=680, justify="left")
        self.preview_title.pack(anchor="w", pady=(10, 2))
        self.preview_meta = ctk.CTkLabel(self.preview_frame, text="", font=(FONT, 13))
        self.preview_meta.pack(anchor="w", pady=(0, 12))

        fmt_row = ctk.CTkFrame(inner, fg_color="transparent")
        fmt_row.pack(fill="x", pady=(10, 0))

        mode_col = ctk.CTkFrame(fmt_row, fg_color="transparent")
        mode_col.pack(side="left", expand=True, fill="x", padx=(0, 6))
        ctk.CTkLabel(mode_col, text="Download as", font=(FONT, 13, "bold")).pack(anchor="w")
        self.mode_seg = ctk.CTkOptionMenu(
            mode_col, values=["Auto", "MP4", "MP3"], font=(FONT, 14),
            fg_color=BLUE, button_color="#0A4FD6", button_hover_color="#083EA8",
            dropdown_fg_color=("#FFFFFF", "#1A2230"), corner_radius=16, height=36,
        )
        self.mode_seg.set("Auto")
        self.mode_seg.pack(fill="x", pady=(4, 0))

        qual_col = ctk.CTkFrame(fmt_row, fg_color="transparent")
        qual_col.pack(side="left", expand=True, fill="x", padx=(6, 0))
        ctk.CTkLabel(qual_col, text="Quality", font=(FONT, 13, "bold")).pack(anchor="w")
        self.format_var = StringVar(value="Best quality")
        self.format_menu = ctk.CTkOptionMenu(
            qual_col, variable=self.format_var, values=["Best quality"], font=(FONT, 13),
            fg_color=BLUE, button_color="#0A4FD6", button_hover_color="#083EA8",
            dropdown_fg_color=("#FFFFFF", "#1A2230"), corner_radius=16, height=36,
            state="disabled",
        )
        self.format_menu.pack(fill="x", pady=(4, 0))

        self.playlist_var = ctk.BooleanVar(value=False)
        ctk.CTkCheckBox(self.preview_frame, text="Whole playlist", variable=self.playlist_var,
                        font=(FONT, 14)).pack(anchor="w", pady=(0, 14))

        self.download_btn = ctk.CTkButton(
            self.preview_frame, text="Download", height=52, corner_radius=26, fg_color=BLUE,
            font=(FONT, 17, "bold"), command=self._start_from_preview,
        )
        self.download_btn.pack(fill="x", pady=(0, 18))

    # ---- Downloads ----
    def _build_downloads(self, parent):
        head = ctk.CTkFrame(parent, fg_color="transparent")
        head.pack(fill="x", padx=26, pady=(22, 6))
        ctk.CTkLabel(head, text="Downloads", font=(FONT, 26, "bold")).pack(side="left")
        ctk.CTkButton(head, text="Clear finished", corner_radius=16, fg_color="transparent",
                      text_color=("#0B5FFF", "#7FB0FF"), command=self._clear_finished).pack(side="right")
        self.downloads_list = ctk.CTkScrollableFrame(parent, fg_color="transparent")
        self.downloads_list.pack(fill="both", expand=True, padx=20, pady=(4, 16))
        self.downloads_empty = ctk.CTkLabel(
            self.downloads_list, text="Nothing here yet.\nPaste a link on the Home tab to download your first video.",
            font=(FONT, 14),
        )
        self.downloads_empty.pack(pady=30)

    # ---- Library ----
    def _build_library(self, parent):
        head = ctk.CTkFrame(parent, fg_color="transparent")
        head.pack(fill="x", padx=26, pady=(22, 6))
        ctk.CTkLabel(head, text="Library", font=(FONT, 26, "bold")).pack(side="left")
        ctk.CTkButton(head, text="Refresh", corner_radius=16, width=90, command=self._refresh_library).pack(side="right")
        ctk.CTkLabel(parent, text="Everything in your MediaGrab folder, newest first.",
                     font=(FONT, 12)).pack(anchor="w", padx=26)
        self.library_list = ctk.CTkScrollableFrame(parent, fg_color="transparent")
        self.library_list.pack(fill="both", expand=True, padx=20, pady=(8, 16))
        self.library_empty = ctk.CTkLabel(self.library_list, text="No downloads yet.", font=(FONT, 14))
        self.library_empty.pack(pady=30)

    # ---- Accounts ----
    def _build_accounts(self, parent):
        ctk.CTkLabel(parent, text="Accounts", font=(FONT, 26, "bold")).pack(anchor="w", padx=26, pady=(22, 4))
        ctk.CTkLabel(
            parent,
            text="Sign in once per site. MediaGrab opens the site in a real browser window, saves the session on this PC only, and uses it automatically for matching links.",
            font=(FONT, 13), wraplength=640, justify="left",
        ).pack(anchor="w", padx=26, pady=(0, 12))
        self.accounts_rows = ctk.CTkFrame(parent, fg_color="transparent")
        self.accounts_rows.pack(fill="x", padx=26)
        ctk.CTkLabel(
            parent, text="YouTube: use public videos, browser cookies, or an imported cookies.txt (Settings).",
            font=(FONT, 12), text_color=("gray45", "gray65"), wraplength=640, justify="left",
        ).pack(anchor="w", padx=26, pady=(12, 0))
        ctk.CTkButton(parent, text="Manage sign-ins…", corner_radius=18, width=180,
                      command=lambda: core.AccountsDialog(self)).pack(anchor="w", padx=26, pady=(14, 0))

    def _refresh_accounts(self):
        for child in self.accounts_rows.winfo_children():
            child.destroy()
        for name, info in core.ACCOUNTS.items():
            row = ctk.CTkFrame(self.accounts_rows, corner_radius=14)
            row.pack(fill="x", pady=4)
            path = core.session_file(info["key"])
            if path.is_file():
                when = datetime.fromtimestamp(path.stat().st_mtime).strftime("%Y-%m-%d %H:%M")
                status = f"Signed in - saved {when}"
            else:
                status = "Not signed in"
            ctk.CTkLabel(row, text=name, font=(FONT, 15, "bold")).pack(side="left", padx=14, pady=10)
            ctk.CTkLabel(row, text=status, font=(FONT, 12), text_color=("gray45", "gray65")).pack(side="left", padx=6)
            ctk.CTkButton(row, text="Sign in", width=90, corner_radius=16,
                          command=lambda: core.AccountsDialog(self)).pack(side="right", padx=10, pady=8)

    # ---- Settings ----
    def _build_settings(self, parent):
        scroll = ctk.CTkScrollableFrame(parent, fg_color="transparent")
        scroll.pack(fill="both", expand=True)
        inner = ctk.CTkFrame(scroll, fg_color="transparent")
        inner.pack(fill="x", padx=26, pady=(22, 16))
        ctk.CTkLabel(inner, text="Settings", font=(FONT, 26, "bold")).pack(anchor="w", pady=(0, 14))

        ctk.CTkLabel(inner, text="Save videos to", font=(FONT, 15, "bold")).pack(anchor="w")
        row = ctk.CTkFrame(inner, fg_color="transparent")
        row.pack(fill="x", pady=(6, 16))
        ctk.CTkEntry(row, textvariable=self.folder_var, font=(FONT, 13), height=38, corner_radius=14).pack(side="left", fill="x", expand=True)
        ctk.CTkButton(row, text="Browse…", width=100, corner_radius=14, command=self._browse_folder).pack(side="left", padx=(8, 0))

        ctk.CTkLabel(inner, text="Cookies file (for sites like YouTube)", font=(FONT, 15, "bold")).pack(anchor="w")
        self.imported_path = core.STORAGE_ROOT / "imported_cookies.txt"
        self.imported_label = ctk.CTkLabel(inner, text=self._imported_text(), font=(FONT, 12))
        self.imported_label.pack(anchor="w", pady=(6, 6))
        row2 = ctk.CTkFrame(inner, fg_color="transparent")
        row2.pack(anchor="w", pady=(0, 16))
        ctk.CTkButton(row2, text="Import cookies.txt", corner_radius=16, command=self._import_cookies).pack(side="left")
        ctk.CTkButton(row2, text="Remove", width=90, corner_radius=16, fg_color="transparent",
                      command=self._remove_imported).pack(side="left", padx=8)

        ctk.CTkLabel(inner, text="Download engine", font=(FONT, 15, "bold")).pack(anchor="w")
        ver = getattr(getattr(core, "yt_dlp", None), "version", None)
        ver_text = getattr(ver, "__version__", "?") if ver else "not installed"
        ctk.CTkLabel(inner, text=f"yt-dlp {ver_text}", font=(FONT, 13)).pack(anchor="w", pady=(6, 2))
        self.engine_status = ctk.CTkLabel(inner, text="Sites change often — if downloads suddenly fail, update the engine first.",
                                          font=(FONT, 12), text_color=("gray45", "gray65"), wraplength=620, justify="left")
        self.engine_status.pack(anchor="w", pady=(0, 8))
        self.update_btn = ctk.CTkButton(inner, text="Update yt-dlp engine", corner_radius=18, width=200,
                                        command=self._update_engine)
        self.update_btn.pack(anchor="w", pady=(0, 16))

        ctk.CTkLabel(inner, text="App updates", font=(FONT, 15, "bold")).pack(anchor="w")
        ctk.CTkLabel(inner, text=f"Current version: {APP_VERSION}", font=(FONT, 13)).pack(anchor="w", pady=(6, 2))
        self.app_update_status = ctk.CTkLabel(inner, text="MediaGrab also checks automatically when it opens.",
                                              font=(FONT, 12), text_color=("gray45", "gray65"))
        self.app_update_status.pack(anchor="w", pady=(0, 8))
        self.check_updates_btn = ctk.CTkButton(inner, text="Check for updates", corner_radius=18, width=200,
                                               command=self._manual_check_updates)
        self.check_updates_btn.pack(anchor="w", pady=(0, 16))

        ctk.CTkLabel(inner, text="About", font=(FONT, 15, "bold")).pack(anchor="w")
        ctk.CTkLabel(
            inner,
            text=f"MediaGrab Desktop {APP_VERSION} — clean interface over the same engine as the classic app.\nDownload only content you own or have permission to download.",
            font=(FONT, 12), wraplength=620, justify="left",
        ).pack(anchor="w", pady=(6, 0))

    def _imported_text(self):
        return f"Imported: {self.imported_path.name}" if self.imported_path.is_file() else "No imported cookies.txt"

    # ------------------------------------------------------------- actions ---
    def _on_url_changed(self, *_args):
        raw = self.url_var.get()
        self._update_chip(raw)
        if raw.strip():
            self.clear_btn.grid()
        else:
            self.clear_btn.grid_remove()
        if self._preview_after_id is not None:
            try:
                self.after_cancel(self._preview_after_id)
            except Exception:
                pass
            self._preview_after_id = None
        if is_plausible_url(raw):
            self._preview_after_id = self.after(650, self._schedule_preview)

    def _update_chip(self, raw):
        if not is_plausible_url(raw):
            self.chip.pack_forget()
            return
        label, mono, fg, tc = detect_platform(raw)
        self.chip.configure(fg_color=fg)
        self.chip_icon.configure(text=mono, text_color="white", fg_color=tc)
        self.chip_label.configure(text=label, text_color=tc)
        self.chip.pack(anchor="w", pady=(10, 0))

    def _clear_url(self):
        self.url_var.set("")
        self._hide_preview()
        self.url_entry.focus_set()

    def _paste(self):
        try:
            text = self.clipboard_get().strip()
        except Exception:
            return
        if text:
            self.url_var.set(text)

    def _schedule_preview(self):
        self._preview_after_id = None
        raw = self.url_var.get()
        if not is_plausible_url(raw):
            return
        url = normalize_url(raw)
        self._preview_token += 1
        token = self._preview_token
        self._hide_error()
        self.loading_frame.pack(anchor="w", pady=(12, 0))
        self.loading_bar.start()
        self.empty_label.pack_forget()
        threading.Thread(target=self._preview_worker, args=(token, url), daemon=True).start()

    def _retry_preview(self):
        self._schedule_preview()

    def _hide_error(self):
        self.error_frame.pack_forget()

    def _hide_preview(self):
        self.preview_frame.pack_forget()
        self._preview_token += 1

    def _show_preview(self, preview: Preview):
        self.preview = preview
        self.format_map = {"Best quality": ""}
        values = ["Best quality"]
        for label, selector in preview.formats:
            if label not in self.format_map:
                self.format_map[label] = selector
                values.append(label)
        self.format_menu.configure(values=values, state="normal")
        self.format_var.set("Best quality")
        meta_bits = [b for b in [preview.uploader, fmt_duration(preview.duration)] if b]
        self.preview_title.configure(text=preview.title)
        self.preview_meta.configure(text=" • ".join(meta_bits))
        if preview.pil_image is not None:
            fitted = ImageOps.fit(preview.pil_image.convert("RGB"), (760, 220))
            self._thumb_img = ctk.CTkImage(light_image=fitted, dark_image=fitted, size=(760, 220))
            self.thumb_label.configure(image=self._thumb_img, text="")
        else:
            self.thumb_label.configure(image=None, text="")
        self.preview_frame.pack(fill="x", pady=(8, 0))

    def _current_format(self):
        label = self.format_var.get()
        return label, self.format_map.get(label, "")

    def _enqueue(self, url, title, pil_image, thumb_url, mode_key, mode_label, playlist, fmt_label, fmt_selector,
                 referer=""):
        self._job_seq += 1
        job = Job(self._job_seq, url, title or url, mode_label, mode_key, playlist,
                  format_selector=fmt_selector, format_label=fmt_label, referer=referer,
                  thumbnail_url=thumb_url or "", pil_image=pil_image)
        self.jobs[job.jid] = job
        self._add_job_card(job)
        self.work_queue.put(job)
        self._show_page("downloads")

    def _start_from_preview(self):
        if self.preview is None:
            return
        mode_label = self.mode_seg.get()
        mode_key = {"Auto": "auto", "MP4": "mp4", "MP3": "mp3"}[mode_label]
        fmt_label, fmt_selector = self._current_format()
        title = self.preview.title
        thumb_url = self.preview.thumbnail_url
        pil = self.preview.pil_image.copy() if self.preview.pil_image is not None else None
        url = self.preview.webpage_url or normalize_url(self.url_var.get())
        self._enqueue(url, title, pil, thumb_url, mode_key, mode_label,
                      bool(self.playlist_var.get()), fmt_label, fmt_selector,
                      referer=self.referer_var.get().strip())
        self.url_var.set("")
        self._hide_preview()
        self.preview = None

    def _download_anyway(self):
        raw = self.url_var.get().strip()
        if not raw:
            return
        self._enqueue(normalize_url(raw), raw, None, "", "auto", "Auto", False, "Best quality", "")

    def _browse_folder(self):
        chosen = filedialog.askdirectory(initialdir=self.folder_var.get() or str(Path.home()))
        if chosen:
            self.folder_var.set(chosen)

    def _import_cookies(self):
        chosen = filedialog.askopenfilename(filetypes=[("Cookies text file", "*.txt"), ("All files", "*.*")])
        if not chosen:
            return
        try:
            self.imported_path.parent.mkdir(parents=True, exist_ok=True)
            self.imported_path.write_bytes(Path(chosen).read_bytes())
        except OSError:
            pass
        self.imported_label.configure(text=self._imported_text())

    def _remove_imported(self):
        try:
            self.imported_path.unlink(missing_ok=True)
        except TypeError:  # older Python without missing_ok
            if self.imported_path.exists():
                self.imported_path.unlink()
        self.imported_label.configure(text=self._imported_text())

    def _check_updates_startup(self):
        try:
            info = fetch_latest_update()
        except Exception:
            return  # offline / rate-limited: stay silent on launch
        if info and info["version"] != load_dismissed_update():
            self.messages.put(("update_available", info))

    def _manual_check_updates(self):
        self.check_updates_btn.configure(state="disabled", text="Checking…")
        self.app_update_status.configure(text="Checking for updates…")
        def run():
            if not GITHUB_OWNER:
                self.messages.put(("update_check_done", None, "notconfigured"))
                return
            try:
                self.messages.put(("update_check_done", fetch_latest_update(), ""))
            except Exception as exc:
                self.messages.put(("update_check_done", None, str(exc)))
        threading.Thread(target=run, daemon=True).start()

    def _show_update_popup(self, info):
        """In-app updater popup: downloads the zip inside the app (progress bar),
        then a helper script swaps the files and relaunches - no browser/GitHub page."""
        if self._update_popup_open:
            return
        self._update_popup_open = True
        win = ctk.CTkToplevel(self)
        win.title("Update available")
        win.geometry("460x340")
        win.transient(self)
        try:
            win.grab_set()
        except Exception:
            pass

        def close(save_dismiss=False):
            if save_dismiss:
                save_dismissed_update(info["version"])
            self._update_popup_open = False
            try:
                win.destroy()
            except Exception:
                pass

        body = ctk.CTkFrame(win, fg_color="transparent")
        body.pack(fill="both", expand=True, padx=20, pady=16)
        ctk.CTkLabel(body, text="Update available", font=(FONT, 19, "bold")).pack(anchor="w")
        text = f"MediaGrab {info['version']} is ready. It will download inside the app, then restart automatically."
        if info.get("notes"):
            text += "\n\n" + info["notes"][:300]
        ctk.CTkLabel(body, text=text, font=(FONT, 13), justify="left", wraplength=400).pack(anchor="w", pady=(8, 0))

        self._upd_status = ctk.CTkLabel(body, text="", font=(FONT, 12), wraplength=400, justify="left")
        self._upd_bar = ctk.CTkProgressBar(body, mode="determinate")
        self._upd_bar.pack(fill="x", pady=(12, 4))
        self._upd_bar.set(0)
        self._upd_bar.pack_forget()
        self._upd_status.pack_forget()

        row = ctk.CTkFrame(body, fg_color="transparent")
        row.pack(side="bottom", anchor="e", pady=(14, 0))
        self._upd_later_btn = ctk.CTkButton(row, text="Later", width=90, corner_radius=16, fg_color="transparent",
                                            command=lambda: close(save_dismiss=True))
        self._upd_later_btn.pack(side="left", padx=(0, 8))
        self._upd_update_btn = ctk.CTkButton(
            row, text="Update now", width=140, corner_radius=16, fg_color=BLUE,
            command=lambda: self._start_update_download(info),
        )
        self._upd_update_btn.pack(side="left")
        win.protocol("WM_DELETE_WINDOW",
                     lambda: None if getattr(self, "_upd_downloading", False) else close(save_dismiss=True))
        try:
            win.update_idletasks()
            x = self.winfo_rootx() + (self.winfo_width() - 460) // 2
            y = self.winfo_rooty() + (self.winfo_height() - 340) // 2
            win.geometry(f"+{max(x, 0)}+{max(y, 0)}")
        except Exception:
            pass
        win.lift()

    def _start_update_download(self, info):
        url = info.get("url") or info.get("page") or ""
        if not url:
            return
        self._upd_downloading = True
        self._upd_update_btn.configure(state="disabled", text="Downloading…")
        self._upd_later_btn.configure(state="disabled")
        self._upd_status.configure(text="Downloading update inside the app…")
        self._upd_status.pack(anchor="w", pady=(10, 0))
        self._upd_bar.pack(fill="x", pady=(6, 4))
        self._upd_bar.configure(mode="indeterminate")
        self._upd_bar.start()
        threading.Thread(target=self._update_download_worker, args=(info, url), daemon=True).start()

    def _update_download_worker(self, info, url):
        try:
            updates_dir = core.STORAGE_ROOT / "updates"
            updates_dir.mkdir(parents=True, exist_ok=True)
            dest = updates_dir / f"MediaGrabDesktop-{info['version']}.zip"
            tmp = dest.with_suffix(".zip.download")
            req = urllib.request.Request(url, headers={"User-Agent": "MediaGrab-Desktop"})
            with urllib.request.urlopen(req, timeout=30) as resp, tmp.open("wb") as out:
                total = int(resp.headers.get("Content-Length") or 0) or None
                done = 0
                while True:
                    chunk = resp.read(256 * 1024)
                    if not chunk:
                        break
                    out.write(chunk)
                    done += len(chunk)
                    self.messages.put(("update_progress", (done / total) if total else None))
            tmp.replace(dest)
            self.messages.put(("update_downloaded", info, str(dest)))
        except Exception as exc:
            self.messages.put(("update_failed", str(exc)))

    def _finish_self_update(self, info, zip_path):
        """Launch a detached PowerShell helper: wait for this app to exit, swap in
        the new files, relaunch. The app then closes itself so files unlock."""
        updates_dir = Path(zip_path).parent
        target_dir = Path(sys.executable).parent if getattr(sys, "frozen", False) else Path(__file__).parent
        stage = updates_dir / f"stage-{info['version']}"

        def q(p):
            return str(p).replace("'", "''")

        script = updates_dir / "apply-update.ps1"
        script.write_text(
            "$ErrorActionPreference = 'SilentlyContinue'\n"
            f"$zip = '{q(zip_path)}'\n"
            f"$target = '{q(target_dir)}'\n"
            f"$stage = '{q(stage)}'\n"
            "for ($i = 0; $i -lt 120; $i++) {\n"
            "  if (-not (Get-Process MediaGrab -ErrorAction SilentlyContinue)) { break }\n"
            "  Start-Sleep -Milliseconds 500\n"
            "}\n"
            "Remove-Item $stage -Recurse -Force -ErrorAction SilentlyContinue\n"
            "New-Item -ItemType Directory -Force $stage | Out-Null\n"
            "Expand-Archive -LiteralPath $zip -DestinationPath $stage -Force\n"
            "Copy-Item (Join-Path $stage '*') $target -Recurse -Force\n"
            "Start-Process (Join-Path $target 'MediaGrab.exe')\n",
            encoding="utf-8",
        )
        creation_flags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
        subprocess.Popen(
            ["powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", str(script)],
            creationflags=creation_flags, close_fds=True,
        )
        self.after(800, self.destroy)

    def _update_engine(self):
        self.update_btn.configure(state="disabled", text="Updating…")
        def run():
            try:
                result = subprocess.run(
                    [sys.executable, "-m", "pip", "install", "-U", "yt-dlp"],
                    capture_output=True, text=True, timeout=600,
                )
                ok = result.returncode == 0
            except Exception:
                ok = False
            self.messages.put(("engine_done", ok))
        threading.Thread(target=run, daemon=True).start()

    # ------------------------------------------------------------ downloads ---
    def _add_job_card(self, job: Job):
        if hasattr(self, "downloads_empty"):
            try:
                self.downloads_empty.pack_forget()
            except Exception:
                pass
        frame = ctk.CTkFrame(self.downloads_list, corner_radius=16)
        frame.pack(fill="x", pady=5, padx=4)
        platform_label, mono, fg, tc = detect_platform(job.url)
        if job.pil_image is not None:
            try:
                fitted = ImageOps.fit(job.pil_image.convert("RGB"), (150, 84))
                img = ctk.CTkImage(light_image=fitted, dark_image=fitted, size=(150, 84))
                ctk.CTkLabel(frame, image=img, text="").pack(side="left", padx=(10, 4), pady=10)
                job._img = img  # keep reference alive
            except Exception:
                ctk.CTkLabel(frame, text=mono, font=(FONT, 14, "bold"), fg_color=tc, text_color="white",
                             corner_radius=10, width=54, height=54).pack(side="left", padx=(10, 4), pady=10)
        else:
            ctk.CTkLabel(frame, text=mono, font=(FONT, 14, "bold"), fg_color=tc, text_color="white",
                         corner_radius=10, width=54, height=54).pack(side="left", padx=(10, 4), pady=10)
        body = ctk.CTkFrame(frame, fg_color="transparent")
        body.pack(side="left", fill="x", expand=True, padx=(6, 10), pady=10)
        ctk.CTkLabel(body, text=job.title, font=(FONT, 14, "bold"), wraplength=520, justify="left").pack(anchor="w")
        meta = " • ".join(x for x in [platform_label, job.format_label or job.mode_label] if x)
        status = ctk.CTkLabel(body, text=f"{meta} • Queued", font=(FONT, 12),
                              text_color=("gray35", "gray70"), anchor="w")
        status.pack(anchor="w", pady=(2, 6))
        bar = ctk.CTkProgressBar(body, mode="determinate")
        bar.set(0)
        bar.pack(fill="x", pady=(0, 8))
        err = ctk.CTkLabel(body, text="", font=(FONT, 11), text_color=("#B3261E", "#FF8A80"),
                           wraplength=520, justify="left")
        actions = ctk.CTkFrame(body, fg_color="transparent")
        actions.pack(anchor="w")
        ctk.CTkButton(actions, text="Cancel", width=90, corner_radius=16,
                      command=self._cancel_current).pack(side="left")
        job.frame, job.bar, job.status_label, job.error_label, job.actions = frame, bar, status, err, actions
        job._meta = (platform_label, job.format_label or job.mode_label)

    def _cancel_current(self):
        self.cancel_event.set()

    def _clear_finished(self):
        for jid, job in list(self.jobs.items()):
            if job.state in ("DONE", "FAILED", "CANCELLED"):
                if job.frame is not None:
                    job.frame.destroy()
                del self.jobs[jid]
        if not self.jobs:
            self.downloads_empty.pack(pady=30)

    def _worker_loop(self):
        while True:
            job = self.work_queue.get()
            try:
                self._run_job(job)
            except Exception as exc:  # never let the worker die silently
                self.messages.put(("job_failed", job.jid, str(exc)))
            finally:
                self.work_queue.task_done()

    def _resolve_cookies(self, url):
        """Returns (cookie_path_or_None, temp_path_or_None_to_delete)."""
        name, info = core.account_for_url(url)
        if info and core.has_session(info["key"]):
            try:
                tmp = core.materialize_session(info["key"])
                return str(tmp), tmp
            except Exception:
                return None, None
        if self.imported_path.is_file():
            return str(self.imported_path), None
        return None, None

    def _preview_worker(self, token, url):
        temp = None
        try:
            cookiefile, temp = self._resolve_cookies(url)
            params = {
                "quiet": True, "noprogress": True, "noplaylist": True,
                "skip_download": True, "logger": core.QueueLogger(self.messages),
            }
            if cookiefile:
                params["cookiefile"] = cookiefile
            referer = self.referer_var.get().strip()
            if referer:
                params["http_headers"] = {"Referer": referer}
            runtimes = {n: {} for n in ("node", "deno") if shutil.which(n)}
            if runtimes:
                params["js_runtimes"] = runtimes
            if core.yt_dlp is None:
                raise RuntimeError("yt-dlp is not installed")
            try:
                with core.yt_dlp.YoutubeDL(params) as ydl:
                    info = ydl.extract_info(url, download=False)
            except Exception:
                origin = "" if referer else referer_origin(url)
                if not origin:
                    raise
                params["http_headers"] = {"Referer": origin}
                with core.yt_dlp.YoutubeDL(params) as ydl:
                    info = ydl.extract_info(url, download=False)
            if info and info.get("_type") == "playlist" and info.get("entries"):
                entries = [e for e in info["entries"] if e]
                if entries:
                    info = entries[0]
            if not info:
                raise RuntimeError("No video found at this link")
            pil_image = None
            thumb_url = info.get("thumbnail") or ""
            if thumb_url:
                try:
                    req = urllib.request.Request(thumb_url, headers={"User-Agent": "Mozilla/5.0"})
                    with urllib.request.urlopen(req, timeout=15) as resp:
                        data = resp.read(3_000_000)
                    pil_image = Image.open(io.BytesIO(data))
                    pil_image.load()
                except Exception:
                    pil_image = None
            preview = Preview(
                title=info.get("title") or url,
                uploader=info.get("uploader") or "",
                duration=info.get("duration") or 0,
                thumbnail_url=thumb_url,
                webpage_url=info.get("webpage_url") or url,
                pil_image=pil_image,
                formats=curated_formats(info),
            )
            self.messages.put(("preview_done", token, preview))
        except Exception as exc:
            self.messages.put(("preview_error", token, str(exc)))
        finally:
            if temp is not None:
                try:
                    temp.unlink(missing_ok=True)
                except TypeError:
                    if temp.exists():
                        temp.unlink()
                except OSError:
                    pass

    def _run_job(self, job: Job):
        self.cancel_event.clear()
        self.messages.put(("job_started", job.jid))
        temp = None
        gallery_proc = None
        try:
            cookiefile, temp = self._resolve_cookies(job.url)
            folder = Path(self.folder_var.get().strip() or core.DEFAULT_FOLDER)
            folder.mkdir(parents=True, exist_ok=True)
            if job.mode_key == "mp3":
                selector, merge = "ba/b", None
            elif job.mode_key == "mp4":
                selector, merge = "bv*[ext=mp4]+ba[ext=m4a]/b[ext=mp4]/bv*+ba/b", "mp4"
            else:
                selector, merge = "bv*+ba/b", "mp4/mkv"
            if job.format_selector:
                selector = job.format_selector
                if "+" in selector and job.mode_key != "mp4":
                    merge = "mp4/mkv"
            params = {
                "format": selector,
                "outtmpl": str(folder / "%(extractor_key)s" / "%(title).120B [%(id)s].%(ext)s"),
                "noplaylist": not job.playlist,
                "quiet": True, "noprogress": True,
                "logger": core.QueueLogger(self.messages),
                "progress_hooks": [lambda d, j=job: self._progress(j, d)],
                "retries": 5, "fragment_retries": 5, "extractor_retries": 3,
                "windowsfilenames": True, "trim_file_name": 120, "continuedl": True,
            }
            if merge:
                params["merge_output_format"] = merge
            if job.mode_key == "mp3":
                params["postprocessors"] = [{"key": "FFmpegExtractAudio",
                                             "preferredcodec": "mp3", "preferredquality": "192"}]
            runtimes = {n: {} for n in ("node", "deno") if shutil.which(n)}
            if runtimes:
                params["js_runtimes"] = runtimes
            if cookiefile:
                params["cookiefile"] = cookiefile
            if job.referer:
                params["http_headers"] = {"Referer": job.referer}
            try:
                with core.yt_dlp.YoutubeDL(params) as ydl:
                    ydl.download([job.url])
            except Exception:
                origin = "" if job.referer else referer_origin(job.url)
                if not origin:
                    raise
                self.messages.put(("log", f"Retrying with Referer {origin}"))
                params["http_headers"] = {"Referer": origin}
                with core.yt_dlp.YoutubeDL(params) as ydl:
                    ydl.download([job.url])
            if self.cancel_event.is_set():
                raise core.Cancelled()
            self.messages.put(("job_done", job.jid))
        except core.Cancelled:
            self.messages.put(("job_cancelled", job.jid))
        except Exception as exc:
            if self.cancel_event.is_set():
                self.messages.put(("job_cancelled", job.jid))
                return
            # Auto mode fallback: image galleries via gallery-dl (same as classic app)
            if job.mode_key == "auto":
                try:
                    self._run_gallery(job, folder)
                    self.messages.put(("job_done", job.jid))
                    return
                except Exception as gallery_exc:
                    if self.cancel_event.is_set():
                        self.messages.put(("job_cancelled", job.jid))
                        return
                    self.messages.put(("job_failed", job.jid, f"{exc} | gallery: {gallery_exc}"))
                    return
            self.messages.put(("job_failed", job.jid, str(exc)))
        finally:
            if gallery_proc is not None and gallery_proc.poll() is None:
                gallery_proc.terminate()
            if temp is not None:
                try:
                    temp.unlink(missing_ok=True)
                except TypeError:
                    if temp.exists():
                        temp.unlink()
                except OSError:
                    pass

    def _run_gallery(self, job, folder):
        self.messages.put(("job_progress", job.jid, None))
        command = core.gallery_command() + ["-d", str(folder)]
        cookiefile, temp = self._resolve_cookies(job.url)
        try:
            if cookiefile:
                command += ["--cookies", cookiefile]
            command.append(job.url)
            creation_flags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
            proc = subprocess.Popen(
                command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                text=True, encoding="utf-8", errors="replace", creationflags=creation_flags,
            )
            while True:
                line = proc.stdout.readline()
                if not line and proc.poll() is not None:
                    break
                if self.cancel_event.is_set():
                    proc.terminate()
                    raise core.Cancelled()
                if not line:
                    time.sleep(0.05)
            if proc.returncode != 0:
                raise RuntimeError(f"gallery-dl exited with code {proc.returncode}")
        finally:
            if temp is not None:
                try:
                    temp.unlink(missing_ok=True)
                except (TypeError, OSError):
                    pass

    def _progress(self, job: Job, data):
        if self.cancel_event.is_set():
            raise core.yt_dlp.utils.DownloadCancelled()
        if data.get("status") == "downloading":
            total = data.get("total_bytes") or data.get("total_bytes_estimate")
            done = data.get("downloaded_bytes") or 0
            frac = (done / total) if total else None
            self.messages.put(("job_progress", job.jid, frac))
        elif data.get("status") == "finished":
            self.messages.put(("job_progress", job.jid, 1.0))

    # ---------------------------------------------------------------- library --
    def _refresh_library(self):
        for child in self.library_list.winfo_children():
            child.destroy()
        folder = Path(self.folder_var.get().strip() or core.DEFAULT_FOLDER)
        exts = {".mp4", ".mkv", ".webm", ".mov", ".mp3", ".m4a", ".wav", ".opus", ".jpg", ".jpeg", ".png", ".gif", ".webp"}
        files = []
        if folder.exists():
            files = sorted(
                (p for p in folder.rglob("*") if p.is_file() and p.suffix.lower() in exts and ".part" not in p.name),
                key=lambda p: p.stat().st_mtime, reverse=True,
            )[:120]
        if not files:
            ctk.CTkLabel(self.library_list, text="No downloads yet.", font=(FONT, 14)).pack(pady=30)
            return
        for path in files:
            row = ctk.CTkFrame(self.library_list, corner_radius=14)
            row.pack(fill="x", pady=4, padx=4)
            when = datetime.fromtimestamp(path.stat().st_mtime).strftime("%Y-%m-%d %H:%M")
            ctk.CTkLabel(row, text=path.name, font=(FONT, 13), wraplength=520, justify="left").pack(anchor="w", padx=12, pady=(8, 0))
            ctk.CTkLabel(row, text=f"{human_size(path.stat().st_size)} • {when}", font=(FONT, 11),
                         text_color=("gray45", "gray65")).pack(anchor="w", padx=12)
            btns = ctk.CTkFrame(row, fg_color="transparent")
            btns.pack(anchor="w", padx=12, pady=(4, 8))
            ctk.CTkButton(btns, text="Open", width=80, corner_radius=14,
                          command=lambda p=path: self._open_file(p)).pack(side="left")
            ctk.CTkButton(btns, text="Folder", width=90, corner_radius=14, fg_color="transparent",
                          text_color=("#0B5FFF", "#7FB0FF"),
                          command=lambda p=path: self._open_file(p.parent)).pack(side="left", padx=6)

    @staticmethod
    def _open_file(path):
        try:
            import os
            os.startfile(str(path))  # Windows shell open (desktop-only API, by design)
        except OSError:
            pass

    # ------------------------------------------------------------------ poll ---
    def _poll(self):
        try:
            while True:
                kind, *rest = self.messages.get_nowait()
                if kind == "log":
                    continue  # background plumbing: intentionally not shown
                elif kind == "preview_done":
                    token, preview = rest
                    if token == self._preview_token:
                        self.loading_bar.stop()
                        self.loading_frame.pack_forget()
                        self._show_preview(preview)
                elif kind == "preview_error":
                    token, message = rest
                    if token == self._preview_token:
                        self.loading_bar.stop()
                        self.loading_frame.pack_forget()
                        self.error_text.configure(text=(message or "Unknown error")[:300])
                        self.error_frame.pack(fill="x", pady=(12, 0))
                elif kind == "job_started":
                    job = self.jobs.get(rest[0])
                    if job:
                        job.state = "DOWNLOADING"
                elif kind == "job_progress":
                    jid, frac = rest
                    job = self.jobs.get(jid)
                    if job and job.bar is not None:
                        job.progress = frac
                        if frac is None:
                            job.bar.configure(mode="indeterminate")
                            job.bar.start()
                            job.status_label.configure(text=f"{job._meta[0]} • {job._meta[1]} • Downloading…")
                        else:
                            job.bar.configure(mode="determinate")
                            job.bar.set(max(0.0, min(1.0, frac)))
                            job.status_label.configure(
                                text=f"{job._meta[0]} • {job._meta[1]} • Downloading • {int(frac * 100)}%")
                elif kind == "job_done":
                    job = self.jobs.get(rest[0])
                    if job:
                        job.state = "DONE"
                        if job.bar is not None:
                            job.bar.configure(mode="determinate")
                            job.bar.set(1.0)
                        if job.status_label is not None:
                            job.status_label.configure(text=f"{job._meta[0]} • {job._meta[1]} • Downloaded")
                        self._replace_actions(job, done=True)
                elif kind == "job_cancelled":
                    job = self.jobs.get(rest[0])
                    if job:
                        job.state = "CANCELLED"
                        if job.status_label is not None:
                            job.status_label.configure(text=f"{job._meta[0]} • {job._meta[1]} • Cancelled")
                        self._replace_actions(job, done=False)
                elif kind == "job_failed":
                    jid, message = rest
                    job = self.jobs.get(jid)
                    if job:
                        job.state = "FAILED"
                        job.error = message
                        if job.status_label is not None:
                            job.status_label.configure(text=f"{job._meta[0]} • {job._meta[1]} • Failed")
                        if job.error_label is not None:
                            first = (message or "").splitlines()[0][:220] if message else ""
                            job.error_label.configure(text=first)
                            job.error_label.pack(anchor="w", pady=(2, 4))
                        self._replace_actions(job, done=False)
                elif kind == "update_available":
                    self._show_update_popup(rest[0])
                elif kind == "update_check_done":
                    info, err = rest[0], rest[1]
                    self.check_updates_btn.configure(state="normal", text="Check for updates")
                    if info:
                        self.app_update_status.configure(text=f"Version {info['version']} is available.")
                        self._show_update_popup(info)
                    elif err == "notconfigured":
                        self.app_update_status.configure(text="Update checks aren't configured for this build yet.")
                    elif err:
                        self.app_update_status.configure(text="Couldn't check for updates — check your internet and try again.")
                    else:
                        self.app_update_status.configure(text="You're up to date.")
                elif kind == "update_progress":
                    frac = rest[0]
                    if frac is not None:
                        self._upd_bar.configure(mode="determinate")
                        self._upd_bar.set(max(0.0, min(1.0, frac)))
                        self._upd_status.configure(text=f"Downloading update… {int(frac * 100)}%")
                elif kind == "update_downloaded":
                    info, zip_path = rest[0], rest[1]
                    self._upd_downloading = True  # finishing: block popup close until app exits
                    self._upd_bar.configure(mode="determinate")
                    self._upd_bar.set(1.0)
                    self._upd_status.configure(text="Download complete — restarting to finish the update…")
                    self._finish_self_update(info, zip_path)
                elif kind == "update_failed":
                    self._upd_downloading = False
                    self._upd_bar.stop()
                    self._upd_bar.set(0)
                    self._upd_status.configure(text=f"Download failed: {rest[0][:160]}")
                    self._upd_update_btn.configure(state="normal", text="Try again")
                    self._upd_later_btn.configure(state="normal")
                elif kind == "engine_done":
                    ok = rest[0]
                    self.update_btn.configure(state="normal", text="Update yt-dlp engine")
                    self.engine_status.configure(
                        text="Engine updated — restart MediaGrab to use the new version." if ok
                        else "Update failed — check your internet connection and try again."
                    )
        except queue.Empty:
            pass
        self.after(100, self._poll)

    def _replace_actions(self, job: Job, done: bool):
        if job.actions is None:
            return
        for child in job.actions.winfo_children():
            child.destroy()
        if done:
            ctk.CTkButton(job.actions, text="Open Library", width=120, corner_radius=16,
                          command=lambda: self._show_page("library")).pack(side="left")
        ctk.CTkButton(job.actions, text="Dismiss", width=90, corner_radius=16, fg_color="transparent",
                      text_color=("#0B5FFF", "#7FB0FF"),
                      command=lambda j=job: self._dismiss_job(j)).pack(side="left", padx=6)

    def _dismiss_job(self, job: Job):
        if job.frame is not None:
            job.frame.destroy()
        self.jobs.pop(job.jid, None)
        if not self.jobs:
            self.downloads_empty.pack(pady=30)

    def _on_close(self):
        self.cancel_event.set()
        self.destroy()


def main():
    if core.yt_dlp is None:
        app = ctk.CTk()
        app.withdraw()
        from tkinter import messagebox
        messagebox.showerror("MediaGrab", "yt-dlp is not installed.\n\nRun: pip install yt-dlp gallery-dl customtkinter")
        app.destroy()
        return
    app = MediaGrabDesktop()
    app.mainloop()


if __name__ == "__main__":
    main()

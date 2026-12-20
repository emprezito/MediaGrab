import ctypes
import importlib.util
import os
import queue
import shutil
import subprocess
import sys
import tempfile
import threading
import time
import tkinter as tk
from ctypes import wintypes
from datetime import datetime
from pathlib import Path
from tkinter import filedialog, messagebox, ttk
from urllib.parse import urlparse

try:
    import yt_dlp
except ImportError:
    yt_dlp = None

APP_NAME = "MediaGrab"
DEFAULT_FOLDER = Path.home() / "Downloads" / APP_NAME
BROWSERS = ["None", "chrome", "edge", "firefox", "brave", "opera", "vivaldi", "chromium", "safari"]
MODES = {
    "Auto - video, or images if there is no video": "auto",
    "Video - best quality": "best",
    "Video - MP4 (most compatible)": "mp4",
    "Audio - MP3": "mp3",
    "Images / gallery only": "images",
}
STORAGE_ROOT = Path(os.environ.get("LOCALAPPDATA") or Path.home()) / APP_NAME
ACCOUNTS = {
    "Instagram": {
        "key": "instagram",
        "login": "https://www.instagram.com/accounts/login/",
        "domains": ("instagram.com",),
        "auth_cookies": ("sessionid",),
    },
    "TikTok": {
        "key": "tiktok",
        "login": "https://www.tiktok.com/login",
        "domains": ("tiktok.com",),
        "auth_cookies": ("sessionid", "sid_tt"),
    },
    "Facebook": {
        "key": "facebook",
        "login": "https://www.facebook.com/login",
        "domains": ("facebook.com",),
        "auth_cookies": ("c_user",),
    },
    "X (Twitter)": {
        "key": "x",
        "login": "https://x.com/i/flow/login",
        "domains": ("x.com", "twitter.com"),
        "auth_cookies": ("auth_token",),
    },
    "Reddit": {
        "key": "reddit",
        "login": "https://www.reddit.com/login/",
        "domains": ("reddit.com",),
        "auth_cookies": ("reddit_session",),
    },
    "Threads": {
        "key": "threads",
        "login": "https://www.threads.net/login",
        "domains": ("threads.net", "threads.com"),
        "auth_cookies": ("sessionid",),
    },
}


class Cancelled(Exception):
    pass


def human_bytes(value):
    if value is None:
        return "?"
    value = float(value)
    for unit in ("B", "KB", "MB", "GB", "TB"):
        if value < 1024 or unit == "TB":
            return f"{int(value)} B" if unit == "B" else f"{value:.1f} {unit}"
        value /= 1024


class QueueLogger:
    def __init__(self, messages):
        self.messages = messages

    def debug(self, message):
        if not message.startswith("[debug] "):
            self.messages.put(("log", message))

    def info(self, message):
        self.debug(message)

    def warning(self, message):
        if not message.startswith("WARNING:"):
            message = "WARNING: " + message
        self.messages.put(("log", message))

    def error(self, message):
        if not message.startswith("ERROR:"):
            message = "ERROR: " + message
        self.messages.put(("log", message))


def gallery_command():
    if importlib.util.find_spec("gallery_dl"):
        return [sys.executable, "-m", "gallery_dl"]
    executable = shutil.which("gallery-dl")
    if executable:
        return [executable]
    raise RuntimeError("gallery-dl is not installed. Run: pip install gallery-dl")


class _DataBlob(ctypes.Structure):
    _fields_ = [("cbData", wintypes.DWORD), ("pbData", ctypes.c_void_p)]


def _dpapi(data, protect):
    crypt32 = ctypes.windll.crypt32
    kernel32 = ctypes.windll.kernel32
    kernel32.LocalFree.argtypes = [ctypes.c_void_p]
    kernel32.LocalFree.restype = ctypes.c_void_p
    buffer = ctypes.create_string_buffer(data, max(len(data), 1))
    blob_in = _DataBlob(len(data), ctypes.cast(buffer, ctypes.c_void_p))
    blob_out = _DataBlob()
    if protect:
        function = crypt32.CryptProtectData
        function.argtypes = [
            ctypes.POINTER(_DataBlob),
            wintypes.LPCWSTR,
            ctypes.POINTER(_DataBlob),
            ctypes.c_void_p,
            ctypes.c_void_p,
            wintypes.DWORD,
            ctypes.POINTER(_DataBlob),
        ]
        function.restype = wintypes.BOOL
    else:
        function = crypt32.CryptUnprotectData
        function.argtypes = [
            ctypes.POINTER(_DataBlob),
            ctypes.POINTER(wintypes.LPWSTR),
            ctypes.POINTER(_DataBlob),
            ctypes.c_void_p,
            ctypes.c_void_p,
            wintypes.DWORD,
            ctypes.POINTER(_DataBlob),
        ]
        function.restype = wintypes.BOOL
    if not function(ctypes.byref(blob_in), None, None, None, None, 0, ctypes.byref(blob_out)):
        raise OSError("Windows DPAPI operation failed")
    try:
        return ctypes.string_at(blob_out.pbData, blob_out.cbData)
    finally:
        kernel32.LocalFree(blob_out.pbData)


def protect_bytes(data):
    if os.name == "nt":
        return b"DPAPI\n" + _dpapi(data, True)
    return b"PLAIN\n" + data


def unprotect_bytes(data):
    if data.startswith(b"DPAPI\n") and os.name == "nt":
        return _dpapi(data[6:], False)
    if data.startswith(b"PLAIN\n"):
        return data[6:]
    return data


def sessions_dir():
    path = STORAGE_ROOT / "sessions"
    path.mkdir(parents=True, exist_ok=True)
    return path


def session_file(key):
    return sessions_dir() / f"{key}.session"


def has_session(key):
    return session_file(key).is_file()


def profile_dir(key):
    path = STORAGE_ROOT / "browser" / key
    path.mkdir(parents=True, exist_ok=True)
    return path


def cookies_to_netscape(cookies):
    lines = ["# Netscape HTTP Cookie File", ""]
    for cookie in cookies:
        domain = str(cookie.get("domain") or "")
        name = str(cookie.get("name") or "")
        value = str(cookie.get("value") or "")
        if not domain or not name:
            continue
        name = name.replace("\t", " ").replace("\r", " ").replace("\n", " ")
        value = value.replace("\t", " ").replace("\r", " ").replace("\n", " ")
        expires = int(cookie.get("expires") or 0)
        if expires < 0:
            expires = 0
        prefix = "#HttpOnly_" if cookie.get("httpOnly") else ""
        lines.append(
            "\t".join(
                [
                    prefix + domain,
                    "TRUE" if domain.startswith(".") else "FALSE",
                    str(cookie.get("path") or "/"),
                    "TRUE" if cookie.get("secure") else "FALSE",
                    str(expires),
                    name,
                    value,
                ]
            )
        )
    return "\n".join(lines) + "\n"


def write_session(key, cookies):
    path = session_file(key)
    temporary = path.with_suffix(".tmp")
    temporary.write_bytes(protect_bytes(cookies_to_netscape(cookies).encode("utf-8")))
    os.replace(temporary, path)


def materialize_session(key):
    text = unprotect_bytes(session_file(key).read_bytes()).decode("utf-8")
    descriptor, name = tempfile.mkstemp(prefix=f"mediagrab_{key}_", suffix=".txt")
    with os.fdopen(descriptor, "w", encoding="utf-8", newline="\n") as handle:
        handle.write(text)
    return Path(name)


def account_for_url(url):
    host = urlparse(url).netloc.lower().split(":")[0]
    for name, info in ACCOUNTS.items():
        if any(host == domain or host.endswith("." + domain) for domain in info["domains"]):
            return name, info
    return None, None


class MediaGrabApp(tk.Tk):
    def __init__(self):
        super().__init__()
        self.title(APP_NAME)
        width, height = 820, 640
        x = max(0, (self.winfo_screenwidth() - width) // 2)
        y = max(0, (self.winfo_screenheight() - height) // 3)
        self.geometry(f"{width}x{height}+{x}+{y}")
        self.minsize(700, 560)
        self.messages = queue.Queue()
        self.cancel_event = threading.Event()
        self.worker = None
        self.accounts_dialog = None
        self.url_var = tk.StringVar()
        self.folder_var = tk.StringVar(value=str(DEFAULT_FOLDER))
        self.mode_var = tk.StringVar(value=next(iter(MODES)))
        self.browser_var = tk.StringVar(value="None")
        self.cookies_file_var = tk.StringVar()
        self.playlist_var = tk.BooleanVar(value=False)
        self.open_when_done_var = tk.BooleanVar(value=False)
        self.status_var = tk.StringVar(value="Ready.")
        self._setup_style()
        self._build_ui()
        self.protocol("WM_DELETE_WINDOW", self._on_close)
        self.after(100, self._poll_messages)

    def _setup_style(self):
        style = ttk.Style(self)
        for theme in ("vista", "clam"):
            if theme in style.theme_names():
                style.theme_use(theme)
                break
        style.configure("Title.TLabel", font=("Segoe UI", 17, "bold"))
        style.configure("Hint.TLabel", foreground="#666666")
        style.configure("Action.TButton", font=("Segoe UI", 10, "bold"))
        style.configure("Status.TLabel", padding=(8, 5))

    def _build_ui(self):
        main = ttk.Frame(self, padding=14)
        main.grid(row=0, column=0, sticky="nsew")
        self.rowconfigure(0, weight=1)
        self.columnconfigure(0, weight=1)
        main.columnconfigure(0, weight=1)
        main.rowconfigure(7, weight=1)

        ttk.Label(main, text=APP_NAME, style="Title.TLabel").grid(row=0, column=0, sticky="w")
        ttk.Label(
            main,
            text="Paste a link from YouTube, TikTok, Instagram, X, Reddit, Facebook, and 1000+ other sites.",
            style="Hint.TLabel",
        ).grid(row=1, column=0, sticky="w", pady=(0, 12))

        url_row = ttk.Frame(main)
        url_row.grid(row=2, column=0, sticky="ew", pady=(0, 8))
        url_row.columnconfigure(1, weight=1)
        ttk.Label(url_row, text="Link").grid(row=0, column=0, padx=(0, 8))
        self.url_entry = ttk.Entry(url_row, textvariable=self.url_var)
        self.url_entry.grid(row=0, column=1, sticky="ew")
        self.url_entry.bind("<Return>", lambda event: self.start_download())
        ttk.Button(url_row, text="Paste", command=self.paste_link, width=8).grid(row=0, column=2, padx=(8, 0))

        folder_row = ttk.Frame(main)
        folder_row.grid(row=3, column=0, sticky="ew", pady=(0, 12))
        folder_row.columnconfigure(1, weight=1)
        ttk.Label(folder_row, text="Save to").grid(row=0, column=0, padx=(0, 8))
        ttk.Entry(folder_row, textvariable=self.folder_var).grid(row=0, column=1, sticky="ew")
        ttk.Button(folder_row, text="Browse...", command=self.browse_folder).grid(row=0, column=2, padx=(8, 0))
        ttk.Button(folder_row, text="Open", command=self.open_folder, width=8).grid(row=0, column=3, padx=(8, 0))

        options = ttk.LabelFrame(main, text="Options", padding=10)
        options.grid(row=4, column=0, sticky="ew", pady=(0, 12))
        options.columnconfigure(1, weight=1)
        ttk.Label(options, text="Download as").grid(row=0, column=0, sticky="w", padx=(0, 8))
        ttk.Combobox(
            options, textvariable=self.mode_var, values=list(MODES), state="readonly", width=46
        ).grid(row=0, column=1, sticky="w", pady=(0, 6))
        ttk.Label(options, text="Browser cookies").grid(row=0, column=2, sticky="w", padx=(16, 8))
        ttk.Combobox(
            options, textvariable=self.browser_var, values=BROWSERS, state="readonly", width=12
        ).grid(row=0, column=3, sticky="w", pady=(0, 6))
        ttk.Label(options, text="Cookies file").grid(row=1, column=0, sticky="w", padx=(0, 8), pady=(2, 0))
        ttk.Entry(options, textvariable=self.cookies_file_var).grid(
            row=1, column=1, columnspan=2, sticky="ew", pady=(2, 0)
        )
        ttk.Button(options, text="Browse...", command=self.browse_cookies_file).grid(
            row=1, column=3, sticky="e", pady=(2, 0)
        )
        ttk.Checkbutton(
            options, text="Download full playlist if the link is one", variable=self.playlist_var
        ).grid(row=2, column=1, columnspan=3, sticky="w", pady=(6, 0))
        ttk.Checkbutton(
            options, text="Open the folder when finished", variable=self.open_when_done_var
        ).grid(row=3, column=1, columnspan=3, sticky="w", pady=(4, 0))
        ttk.Label(
            options,
            text=(
                "Use Accounts to sign in once for Instagram, TikTok, Facebook, X, or Reddit. "
                "YouTube: export a cookies.txt (Google blocks in-app sign-in)."
            ),
            style="Hint.TLabel",
            wraplength=740,
        ).grid(row=4, column=0, columnspan=4, sticky="w", pady=(8, 0))

        actions = ttk.Frame(main)
        actions.grid(row=5, column=0, sticky="ew", pady=(0, 10))
        actions.columnconfigure(0, weight=1)
        ttk.Label(actions, textvariable=self.status_var, style="Hint.TLabel").grid(row=0, column=0, sticky="w")
        ttk.Button(actions, text="Accounts...", command=self.open_accounts).grid(
            row=0, column=1, padx=(8, 0)
        )
        self.cancel_button = ttk.Button(actions, text="Cancel", command=self.cancel_download, state="disabled")
        self.cancel_button.grid(row=0, column=2, padx=(8, 0))
        self.download_button = ttk.Button(
            actions, text="Download", command=self.start_download, style="Action.TButton"
        )
        self.download_button.grid(row=0, column=3, padx=(8, 0))

        self.progress = ttk.Progressbar(main, mode="determinate", maximum=100, value=0)
        self.progress.grid(row=6, column=0, sticky="ew", pady=(0, 12))

        log_frame = ttk.LabelFrame(main, text="Activity", padding=6)
        log_frame.grid(row=7, column=0, sticky="nsew")
        log_frame.rowconfigure(0, weight=1)
        log_frame.columnconfigure(0, weight=1)
        self.log = tk.Text(log_frame, height=10, wrap="word", state="disabled", font=("Consolas", 9))
        scrollbar = ttk.Scrollbar(log_frame, orient="vertical", command=self.log.yview)
        self.log.configure(yscrollcommand=scrollbar.set)
        self.log.grid(row=0, column=0, sticky="nsew")
        scrollbar.grid(row=0, column=1, sticky="ns")

    def paste_link(self):
        try:
            text = self.clipboard_get().strip()
        except tk.TclError:
            return
        if text:
            self.url_var.set(text)

    def browse_folder(self):
        current = Path(self.folder_var.get()) if self.folder_var.get() else DEFAULT_FOLDER
        initial = current if current.exists() else Path.home()
        chosen = filedialog.askdirectory(initialdir=str(initial), title="Choose download folder")
        if chosen:
            self.folder_var.set(chosen)

    def browse_cookies_file(self):
        chosen = filedialog.askopenfilename(
            title="Choose cookies.txt",
            filetypes=[("Cookies text file", "*.txt"), ("All files", "*.*")],
        )
        if chosen:
            self.cookies_file_var.set(chosen)

    def open_accounts(self):
        try:
            if self.accounts_dialog is not None and self.accounts_dialog.winfo_exists():
                self.accounts_dialog.lift()
                self.accounts_dialog.focus_force()
                return
        except tk.TclError:
            pass
        self.accounts_dialog = AccountsDialog(self)

    def open_folder(self, folder=None):
        target = Path(folder or self.folder_var.get())
        try:
            target.mkdir(parents=True, exist_ok=True)
            os.startfile(str(target))
        except OSError as error:
            messagebox.showerror(APP_NAME, f"Cannot open folder:\n{target}\n\n{error}")

    def start_download(self):
        if self.worker and self.worker.is_alive():
            return
        url = self.url_var.get().strip()
        if not url:
            messagebox.showwarning(APP_NAME, "Paste a link first.")
            return
        if "://" not in url:
            url = "https://" + url
            self.url_var.set(url)
        folder = Path(self.folder_var.get().strip() or DEFAULT_FOLDER)
        try:
            folder.mkdir(parents=True, exist_ok=True)
        except OSError as error:
            messagebox.showerror(APP_NAME, f"Cannot create folder:\n{folder}\n\n{error}")
            return
        self.folder_var.set(str(folder))
        cookies_file = self.cookies_file_var.get().strip()
        if cookies_file and not Path(cookies_file).is_file():
            messagebox.showerror(APP_NAME, f"Cookies file not found:\n{cookies_file}")
            return
        self._log(f"\n[{datetime.now():%H:%M:%S}] {url}")
        if cookies_file:
            self._log(f"Using cookies file: {cookies_file}")
        elif self.browser_var.get() != "None":
            self._log(f"Using cookies from {self.browser_var.get()}")
        self.cancel_event.clear()
        self._set_busy(True)
        self._set_progress(0, "Starting...")
        mode = MODES.get(self.mode_var.get(), "auto")
        browser = self.browser_var.get()
        playlist = self.playlist_var.get()
        self.worker = threading.Thread(
            target=self._download,
            args=(url, folder, mode, browser, playlist, cookies_file),
            daemon=True,
        )
        self.worker.start()

    def cancel_download(self):
        if self.worker and self.worker.is_alive():
            self.cancel_event.set()
            self.cancel_button.configure(state="disabled")
            self.status_var.set("Cancelling...")
            self._log("Cancelling...")

    def _download(self, url, folder, mode, browser, playlist, cookies_file):
        temp_session = None
        try:
            if not cookies_file:
                name, info = account_for_url(url)
                if info and has_session(info["key"]):
                    try:
                        temp_session = materialize_session(info["key"])
                        cookies_file = str(temp_session)
                        self.messages.put(("log", f"Using saved {name} sign-in."))
                    except Exception as error:
                        self.messages.put(("log", f"Could not load saved {name} sign-in: {error}"))
            if mode == "images":
                self._download_gallery(url, folder, browser, cookies_file)
            else:
                try:
                    self._download_video(url, folder, mode, browser, playlist, cookies_file)
                except Exception as video_error:
                    if mode != "auto" or self.cancel_event.is_set():
                        raise
                    self.messages.put(("log", f"Video download failed: {video_error}"))
                    self.messages.put(("log", "Trying the image/gallery engine instead..."))
                    try:
                        self._download_gallery(url, folder, browser, cookies_file)
                    except Exception as gallery_error:
                        if self.cancel_event.is_set():
                            raise Cancelled()
                        raise RuntimeError(
                            f"{video_error}\n\nImage/gallery fallback also failed:\n{gallery_error}"
                        )
            if self.cancel_event.is_set():
                raise Cancelled()
            self.messages.put(("done", str(folder)))
        except Cancelled:
            self.messages.put(("cancelled",))
        except Exception as error:
            if self.cancel_event.is_set():
                self.messages.put(("cancelled",))
            else:
                self.messages.put(("error", str(error)))
        finally:
            if temp_session is not None:
                try:
                    temp_session.unlink()
                except OSError:
                    pass

    def _download_video(self, url, folder, mode, browser, playlist, cookies_file):
        if yt_dlp is None:
            raise RuntimeError("yt-dlp is not installed. Run: pip install yt-dlp")
        if mode == "mp3":
            format_selector = "ba/b"
            merge_format = None
        elif mode == "mp4":
            format_selector = "bv*[ext=mp4]+ba[ext=m4a]/b[ext=mp4]/bv*+ba/b"
            merge_format = "mp4"
        else:
            format_selector = "bv*+ba/b"
            merge_format = "mp4/mkv"
        params = {
            "format": format_selector,
            "outtmpl": str(folder / "%(extractor_key)s" / "%(title).120B [%(id)s].%(ext)s"),
            "noplaylist": not playlist,
            "quiet": True,
            "noprogress": True,
            "logger": QueueLogger(self.messages),
            "progress_hooks": [self._progress_hook],
            "retries": 5,
            "fragment_retries": 5,
            "extractor_retries": 3,
            "windowsfilenames": True,
            "trim_file_name": 120,
            "continuedl": True,
        }
        if merge_format:
            params["merge_output_format"] = merge_format
        if mode == "mp3":
            params["postprocessors"] = [
                {"key": "FFmpegExtractAudio", "preferredcodec": "mp3", "preferredquality": "192"}
            ]
        runtimes = {name: {} for name in ("node", "deno") if shutil.which(name)}
        if runtimes:
            params["js_runtimes"] = runtimes
        if cookies_file:
            params["cookiefile"] = cookies_file
        elif browser != "None":
            params["cookiesfrombrowser"] = (browser,)
        with yt_dlp.YoutubeDL(params) as ydl:
            ydl.download([url])

    def _progress_hook(self, data):
        if self.cancel_event.is_set():
            if yt_dlp is not None:
                raise yt_dlp.utils.DownloadCancelled()
            raise Cancelled()
        status = data.get("status")
        if status == "downloading":
            total = data.get("total_bytes") or data.get("total_bytes_estimate")
            done = data.get("downloaded_bytes") or 0
            speed = data.get("speed")
            if total:
                text = f"Downloading - {human_bytes(done)} of {human_bytes(total)}"
                if speed:
                    text += f" ({human_bytes(speed)}/s)"
                self.messages.put(("progress", done / total, text))
            else:
                self.messages.put(("progress", None, f"Downloading - {human_bytes(done)}"))
        elif status == "finished":
            self.messages.put(("progress", 1.0, "Processing..."))

    def _download_gallery(self, url, folder, browser, cookies_file):
        command = gallery_command() + ["-d", str(folder)]
        if cookies_file:
            command += ["--cookies", cookies_file]
        elif browser != "None":
            command += ["--cookies-from-browser", browser]
        command.append(url)
        self.messages.put(("log", "Starting image/gallery engine..."))
        self.messages.put(("progress", None, "Downloading images..."))
        creation_flags = getattr(subprocess, "CREATE_NO_WINDOW", 0) if os.name == "nt" else 0
        process = subprocess.Popen(
            command,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            encoding="utf-8",
            errors="replace",
            creationflags=creation_flags,
        )
        try:
            while True:
                line = process.stdout.readline()
                if line:
                    text = line.rstrip()
                    if text:
                        self.messages.put(("log", text))
                elif process.poll() is not None:
                    break
                else:
                    time.sleep(0.05)
                if self.cancel_event.is_set():
                    process.terminate()
                    raise Cancelled()
        finally:
            if process.poll() is None:
                process.terminate()
                try:
                    process.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    process.kill()
        if self.cancel_event.is_set():
            raise Cancelled()
        if process.returncode != 0:
            raise RuntimeError(f"gallery-dl exited with code {process.returncode}. Check the activity log.")

    def _set_busy(self, busy):
        self.download_button.configure(state="disabled" if busy else "normal")
        self.cancel_button.configure(state="normal" if busy else "disabled")

    def _set_progress(self, fraction, text):
        self.status_var.set(text)
        if fraction is None:
            if self.progress.cget("mode") != "indeterminate":
                self.progress.stop()
                self.progress.configure(mode="indeterminate")
                self.progress.start(12)
        else:
            if self.progress.cget("mode") != "determinate":
                self.progress.stop()
                self.progress.configure(mode="determinate")
            self.progress["value"] = max(0.0, min(100.0, fraction * 100))

    def _poll_messages(self):
        try:
            while True:
                message = self.messages.get_nowait()
                kind = message[0]
                if kind == "log":
                    self._log(message[1])
                elif kind == "progress":
                    self._set_progress(message[1], message[2])
                elif kind == "done":
                    self._set_busy(False)
                    self._set_progress(1.0, f"Saved to {message[1]}")
                    self._log("Finished.")
                    if self.open_when_done_var.get():
                        self.open_folder(message[1])
                elif kind == "cancelled":
                    self._set_busy(False)
                    self.progress.stop()
                    self.progress.configure(mode="determinate")
                    self.progress["value"] = 0
                    self._log("Cancelled.")
                    self.status_var.set("Cancelled.")
                elif kind == "error":
                    self._set_busy(False)
                    self.progress.stop()
                    self.progress.configure(mode="determinate")
                    self.progress["value"] = 0
                    text = str(message[1])
                    if not text.upper().startswith("ERROR"):
                        text = "ERROR: " + text
                    self._log(text)
                    self.status_var.set("Failed. Check the activity log.")
                    tips = []
                    lowered = text.lower()
                    if "sign in to confirm" in lowered:
                        tips.append(
                            "YouTube is asking for a signed-in session. Sign in to YouTube in your browser, "
                            "then choose Browser cookies (quit the browser first) or use an exported cookies.txt file."
                        )
                    if "could not copy" in lowered and "cookie" in lowered:
                        tips.append(
                            "The browser cookie database is locked. Quit Chrome/Edge completely, including "
                            "background processes, and retry, or use a cookies.txt file."
                        )
                    if not tips and any(word in lowered for word in ("login", "log in", "sign in")):
                        tips.append(
                            "If this site needs an account, open Accounts to sign in once "
                            "(Instagram, TikTok, Facebook, X, Reddit), or select a cookies.txt file."
                        )
                    display = "\n\n".join(tips + [text]) if tips else text
                    messagebox.showerror(APP_NAME, display[:4000])
        except queue.Empty:
            pass
        self.after(100, self._poll_messages)

    def _log(self, text):
        self.log.configure(state="normal")
        self.log.insert("end", text.rstrip() + "\n")
        self.log.see("end")
        self.log.configure(state="disabled")

    def _on_close(self):
        if self.worker and self.worker.is_alive():
            if not messagebox.askyesno(APP_NAME, "A download is still running. Quit anyway?"):
                return
            self.cancel_event.set()
        self.destroy()


class AccountsDialog(tk.Toplevel):
    def __init__(self, master):
        super().__init__(master)
        self.title("Accounts")
        self.geometry("660x470")
        self.minsize(620, 440)
        self.transient(master)
        self.messages = queue.Queue()
        self.stop_event = threading.Event()
        self.save_event = threading.Event()
        self.worker = None
        self.rows = {}
        self._build_ui()
        self.protocol("WM_DELETE_WINDOW", self._close)
        self.after(200, self._poll)

    def _build_ui(self):
        frame = ttk.Frame(self, padding=14)
        frame.pack(fill="both", expand=True)
        ttk.Label(frame, text="Accounts", font=("Segoe UI", 14, "bold")).pack(anchor="w")
        ttk.Label(
            frame,
            text=(
                "Sign in once per site. MediaGrab opens Edge or Chrome, saves the session locally with "
                "Windows encryption, and uses it automatically for matching links."
            ),
            style="Hint.TLabel",
            wraplength=610,
        ).pack(anchor="w", pady=(2, 10))
        grid = ttk.Frame(frame)
        grid.pack(fill="x")
        grid.columnconfigure(1, weight=1)
        for index, (name, info) in enumerate(ACCOUNTS.items()):
            ttk.Label(grid, text=name, font=("Segoe UI", 10, "bold")).grid(
                row=index, column=0, sticky="w", pady=4
            )
            status = ttk.Label(grid, text=self._status_text(info["key"]), style="Hint.TLabel")
            status.grid(row=index, column=1, sticky="w", padx=10)
            sign_in = ttk.Button(grid, text="Sign in", command=lambda n=name, i=info: self._start(n, i))
            sign_in.grid(row=index, column=2, padx=4)
            sign_out = ttk.Button(
                grid, text="Sign out", command=lambda n=name, i=info: self._sign_out(n, i)
            )
            sign_out.grid(row=index, column=3, padx=4)
            self.rows[name] = {"status": status, "sign_in": sign_in, "sign_out": sign_out}
        ttk.Label(
            frame,
            text=(
                "YouTube is not listed because Google blocks sign-in from app-controlled browsers. "
                "For YouTube, use public videos or export a cookies.txt file."
            ),
            style="Hint.TLabel",
            wraplength=610,
        ).pack(anchor="w", pady=(10, 0))
        self.status_var = tk.StringVar(value="Choose a site to sign in.")
        ttk.Label(frame, textvariable=self.status_var, style="Hint.TLabel").pack(anchor="w", pady=(12, 4))
        buttons = ttk.Frame(frame)
        buttons.pack(fill="x", pady=(6, 0))
        ttk.Button(buttons, text="Close", command=self._close).pack(side="right", padx=4)
        self.cancel_button = ttk.Button(
            buttons, text="Cancel sign-in", command=self._cancel, state="disabled"
        )
        self.cancel_button.pack(side="right", padx=4)
        self.save_button = ttk.Button(
            buttons, text="Save session", command=self._save, state="disabled", style="Action.TButton"
        )
        self.save_button.pack(side="right", padx=4)

    def _status_text(self, key):
        path = session_file(key)
        if path.is_file():
            saved = datetime.fromtimestamp(path.stat().st_mtime).strftime("%Y-%m-%d %H:%M")
            return f"Signed in - saved {saved}"
        return "Not signed in"

    def _refresh(self):
        for name, info in ACCOUNTS.items():
            self.rows[name]["status"].configure(text=self._status_text(info["key"]))

    def _start(self, name, info):
        if self.worker and self.worker.is_alive():
            return
        for row in self.rows.values():
            row["sign_in"].configure(state="disabled")
            row["sign_out"].configure(state="disabled")
        self.stop_event.clear()
        self.save_event.clear()
        self.save_button.configure(state="normal")
        self.cancel_button.configure(state="normal")
        self.status_var.set(f"Opening a browser for {name}. Sign in there, then click 'Save session'.")
        self.worker = threading.Thread(target=self._sign_in, args=(name, info), daemon=True)
        self.worker.start()

    def _save(self):
        if self.worker and self.worker.is_alive():
            self.save_event.set()
            self.save_button.configure(state="disabled")
            self.status_var.set("Saving session...")

    def _cancel(self):
        if self.worker and self.worker.is_alive():
            self.stop_event.set()
            self.cancel_button.configure(state="disabled")
            self.status_var.set("Closing the sign-in window...")

    def _sign_in(self, name, info):
        try:
            from playwright.sync_api import sync_playwright
        except ImportError:
            self.messages.put(("error", "Playwright is not installed. Run: pip install playwright"))
            return
        context = None
        try:
            with sync_playwright() as playwright:
                last_error = None
                for channel in ("msedge", "chrome"):
                    try:
                        context = playwright.chromium.launch_persistent_context(
                            user_data_dir=str(profile_dir(info["key"])),
                            channel=channel,
                            headless=False,
                            no_viewport=True,
                        )
                        break
                    except Exception as error:
                        last_error = error
                if context is None:
                    self.messages.put(("error", f"Could not open Edge or Chrome.\n\n{last_error}"))
                    return
                try:
                    page = context.pages[0] if context.pages else context.new_page()
                    try:
                        page.goto(info["login_url"], wait_until="domcontentloaded", timeout=90000)
                    except Exception:
                        pass
                    detected = False
                    while True:
                        if self.stop_event.is_set():
                            self.messages.put(("cancelled", name))
                            break
                        if self.save_event.is_set():
                            try:
                                cookies = context.cookies()
                                write_session(info["key"], cookies)
                                self.messages.put(("saved", name, len(cookies)))
                            except Exception as error:
                                self.messages.put(("error", f"Could not save session: {error}"))
                            break
                        try:
                            pages = context.pages
                            if not pages or all(p.is_closed() for p in pages):
                                self.messages.put(("closed", name))
                                break
                            cookies = context.cookies()
                        except Exception:
                            self.messages.put(("closed", name))
                            break
                        if not detected and any(
                            cookie.get("name") in info["auth_cookies"] for cookie in cookies
                        ):
                            detected = True
                            self.messages.put(("detected", name))
                        time.sleep(1.5)
                finally:
                    try:
                        context.close()
                    except Exception:
                        pass
        except Exception as error:
            self.messages.put(("error", str(error)))

    def _reset(self):
        self.save_button.configure(state="disabled")
        self.cancel_button.configure(state="disabled")
        for row in self.rows.values():
            row["sign_in"].configure(state="normal")
            row["sign_out"].configure(state="normal")
        self._refresh()

    def _sign_out(self, name, info):
        if self.worker and self.worker.is_alive():
            return
        if not messagebox.askyesno(
            "Accounts", f"Remove the saved {name} session and its sign-in profile?", parent=self
        ):
            return
        try:
            path = session_file(info["key"])
            if path.exists():
                path.unlink()
            shutil.rmtree(profile_dir(info["key"]), ignore_errors=True)
        except OSError as error:
            messagebox.showerror("Accounts", str(error), parent=self)
            return
        self._refresh()
        self.status_var.set(f"Signed out of {name}.")

    def _poll(self):
        try:
            if not self.winfo_exists():
                return
        except tk.TclError:
            return
        try:
            while True:
                message = self.messages.get_nowait()
                kind = message[0]
                if kind == "detected":
                    self.status_var.set(
                        f"Login detected for {message[1]}. Finish signing in, then click 'Save session'."
                    )
                elif kind == "saved":
                    self.status_var.set(f"Session saved for {message[1]} ({message[2]} cookies).")
                    self._reset()
                elif kind == "cancelled":
                    self.status_var.set("Sign-in cancelled.")
                    self._reset()
                elif kind == "closed":
                    self.status_var.set("The sign-in window was closed without saving.")
                    self._reset()
                elif kind == "error":
                    self.status_var.set("Sign-in failed.")
                    self._reset()
                    messagebox.showerror("Accounts", message[1], parent=self)
        except queue.Empty:
            pass
        self.after(250, self._poll)

    def _close(self):
        self.stop_event.set()
        self.destroy()


def main():
    try:
        ctypes.windll.shcore.SetProcessDpiAwareness(1)
    except Exception:
        pass
    if yt_dlp is None:
        root = tk.Tk()
        root.withdraw()
        messagebox.showerror(
            APP_NAME,
            "yt-dlp is not installed.\n\nOpen a terminal and run:\n    pip install yt-dlp gallery-dl",
        )
        root.destroy()
        return
    app = MediaGrabApp()
    app.mainloop()


if __name__ == "__main__":
    main()

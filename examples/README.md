## Examples for The Console

Optional scripts and modules collected from the [Wiki](https://github.com/Namek/TheConsole/wiki), [NamekDev blog posts](https://www.namekdev.net/topics/dailies/the-console/), and the original proof-of-concept, modernized for **Java 21 + GraalJS** and cross-platform use (Windows, macOS, Linux).

Nothing in this directory is installed or bundled by default.

### Installation

Copy any `.js` file from `scripts/` or any module folder from `modules/` (or copy the `scripts/` and `modules/` folders themselves) into your The Console scripts directory:

* **Windows:** `%APPDATA%\TheConsole\scripts`
* **macOS:** `~/Library/Application Support/TheConsole/scripts`
* **Linux:** `~/.config/TheConsole/scripts`

The Console watches that directory and automatically loads/reloads scripts and modules without restarting.

---

### Single-file scripts (`scripts/`)

Each `.js` file becomes a command named after its filename.

| Script | Command | Description |
| --- | --- | --- |
| [`scripts/clear.js`](scripts/clear.js) | `clear` | Clears the console output. |
| [`scripts/currency.js`](scripts/currency.js) | `currency [amount] <from> <to...>` / `currency refresh` | Check exchange rates and convert amounts (supports 166+ fiat currencies including USD, EUR, PLN, ARS, GBP, plus crypto fallback, `Storage` caching, and TAB completion). |
| [`scripts/help.js`](scripts/help.js) | `help` | Prints a quick reference of built-in commands and keyboard shortcuts. |
| [`scripts/maps.js`](scripts/maps.js) | `maps [query...]` | Opens Google Maps (directly or searching for a place) in the default browser. Works well with aliases, e.g. `alias map maps Warsaw`. |
| [`scripts/md5file.js`](scripts/md5file.js) | `md5file [md5\|sha1\|sha256\|sha512] <filepath>` | Computes a file checksum (defaults to MD5) with file path TAB completion. |
| [`scripts/random.js`](scripts/random.js) | `random [max]` / `random <min> <max>` | Generates random integers. |
| [`scripts/tr.js`](scripts/tr.js) | `tr <text...>` / `tr [from]:<to> <text...>` | Translates text via free Google Translate (by default runs `auto→pl`, `auto→en`, `pl→en`, and `en→pl` in parallel, filters out unchanged/noisy results, highlights spelling/diacritic corrections like `samochod → samochód`, shows brief single-word alternatives, and supports `:to` / `from:to` overrides with TAB completion). |
| [`scripts/wikipedia.js`](scripts/wikipedia.js) | `wikipedia [lang] <query...>` | Opens a Wikipedia search in the browser (`en` by default, or pass a language code like `pl`, `de`, `es`, `fr`; supports TAB completion for language codes). |
| [`scripts/www.js`](scripts/www.js) | `www <url>` | Opens a URL in the default browser (defaults to `https://`). |
| [`scripts/youtube.js`](scripts/youtube.js) | `youtube [query...]` | Opens YouTube or searches videos in the default browser. |

---

### Modules & REPLs (`modules/`)

Each subfolder contains an `index.js` evaluated once per tab.

| Module | Provides | Description |
| --- | --- | --- |
| [`modules/filesystem/`](modules/filesystem/index.js) | Commands: `pwd`, `cd`, `ls`, `cat` | Stateful filesystem navigation with persistent working directory in `Storage`, `~` expansion, and relative/absolute path TAB completion. |
| [`modules/bash_repl/`](modules/bash_repl/index.js) | REPL (`repl set .../bash_repl`) | Persistent Bash REPL with auto-detection on Windows (Git Bash, MSYS2, Cygwin, WSL), macOS, and Linux, plus `compgen` TAB completion. Optionally set `bashPath` in module storage to override the executable path. |
| [`modules/js_repl/`](modules/js_repl/index.js) | REPL (`repl set .../js_repl`) | Custom JavaScript REPL demonstrating the full `commandLineHandler` lifecycle (`init`, `handleCompletion`, `handleExecution`, `dispose`) with property TAB completion. |
| [`modules/rpn_repl/`](modules/rpn_repl/index.js) | REPL (`repl set .../rpn_repl`) | Interactive Reverse Polish Notation calculator REPL (e.g. `3 4 + 2 *` → `14`) with arithmetic, math functions, stack operators, and TAB completion. |

#### Using REPL modules

Run `repl list` in The Console to list discovered REPLs (named `<parentFolder>/<moduleFolder>`, e.g. `modules/bash_repl` or `scripts/bash_repl`), switch with `repl set <name|index>`, and press **Ctrl+E** to return to the default command handler from any active REPL (or type `exit` in REPLs that provide it, such as the example REPLs above).

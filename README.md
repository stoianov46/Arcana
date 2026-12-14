# Arcana

**A local-first research AI-agent system in your terminal.** Ask a question and local models served by [Ollama](https://ollama.com) research it: they search your Obsidian vault, read the web, follow your skills, call helper models (planner, reviewer, Oracul, judge), ask you which angles matter, and write a structured, sourced report back into the vault. The vault is the system's memory, a second brain that grows with every report.
Built with Kotlin and [Mosaic](https://github.com/JakeWharton/mosaic) (Compose for the terminal).

```
./gradlew installDist
app/build/install/arcana/bin/arcana        # or: make install, then "arcana"
make dist                                  # app/build/distributions/arcana.zip: unzip anywhere (needs Java 17+) and run bin/arcana
```

**Search:** the model finds your notes, code and documents (PDF, Word, HTML) by words and by meaning together; three settings in Settings → Search, see [docs/retrieval.md](docs/retrieval.md).

**Plans:** what is not built yet (and why) is in [proposals/](proposals/README.md); `docs/` describes what exists.

**Developing Arcana:** see [docs/development.md](docs/development.md) (JDK 21, isolated dev home, tests, definition of done); users: [docs/distribution.md](docs/distribution.md).

**First start:** with no vault chosen yet Arcana opens a short setup: pick your Obsidian vault folder, then tick what to create in it (the memory file and a skills folder with a guide and the starter skills, both inside the hidden `.arcana/` folder so your vault shows only content; and the output folder). It only creates what is missing. The same can be done without a screen, for a script or a new machine: `arcana --init ~/Obsidian/Vault [--skip memory,skills,output]`; `arcana --mcp` tests the MCP servers of the settings and `arcana --mcp-serve` runs Arcana as a read-only MCP server over the vault ([docs/tools-and-agent.md](docs/tools-and-agent.md)); `arcana --eval <suite>` runs an eval suite and `--eval-generate` makes questions from your notes ([docs/testing.md](docs/testing.md)); `arcana --migrate` moves an older vault's `Skills/` and `ARCANA.md` into `.arcana/`; `arcana --help` lists it. The setup can be run again any time from the command palette ("Set up the vault").

The loop it is built around: **capture** a thought from anywhere (`Ctrl+N` → today's thought file in `Thoughts/`, or a note in a vault folder you choose with `Tab`) → **see** how the vault is doing
(Brain: notes, links, tags, islands, broken links, stale notes) → **think** (Chat: attach notes with `@`, pictures, PDFs and text files with `Ctrl+O` (also in AI notes and Capture),
or answer from the vault with `/vault`; turn on `/tools` and it can search and read your notes and files, ask you questions, and (always after you confirm) change, move or delete them, run commands and read web pages; **skills**: runbooks in your vault (`Skills/<name>/…`) that it follows step by step, picked from the `/` menu; type `/` for the menu of commands, skills and tools, coloured by what each can do) → **shape** (AI notes: summarize, improve, translate, connect…) → **keep** (each session can be

Screens: Brain, Chat, Library (browse by no links / no tags / broken links / stale / tags, with links, backlinks and preview),
AI notes, Usage (a dashboard of tokens, speed, estimated price and habits, and every turn's trace), Evals (every saved eval run side by side: models ranked, suite by model, cases, why they fail, history; a Health page that says what to do next and whether the eval set still fits your models), Settings, Guide, Changelog. In Chat, panes dock around the conversation like an IDE's tool windows (thinking, status, and a trace of the turn: rounds, tool calls, waits, times), as tabs or split sides. `Ctrl+P` opens a command palette with every action.
The vault note `ARCANA.md` holds your standing instructions for the assistant; Arcana creates it the first time and adds it to every chat.
Settings are stored in `~/.config/arcana/config.json` (override with `ARCANA_CONFIG`; `ARCANA_VAULT` sets the default vault path);
chats and token usage live next to it. The `core` module holds the Ollama client, the vault and its index; `app` holds the
Mosaic UI: the design system is the sibling project **Ink** (`../Ink`, run `make publish-local` there first; `design/` keeps only Arcana's own pieces), `navigation/` the sidebar shell, overlays (palette, capture) and footer, `screens/` one file per screen.

Keys (same conventions as CosmoCLI): `1`-`9` and `0` switch screens, `?` shows the key map, `Ctrl+B` folds the sidebar,
`Ctrl+C` twice quits, `Esc` leaves editing and then goes Home.
- Scrolling: `↑`/`↓` (or `k`/`j`) a line, `PgUp`/`PgDn` or `Space` a page, `g`/`G` top/latest.
- Select mode (`s`): `↑`/`↓` move over blocks, `Space` ticks, `a` all, `c` copies, `b` copies code and tables only.
- Text fields: caret and `Home`/`End`, `Alt`/`Ctrl`+`←`/`→` word jumps, `Shift`+movement selects, `Alt+A` selects all,
  `Ctrl+W` / `Alt+Backspace` delete a word, `Ctrl+U` / `Ctrl+K` delete to the line start / end. Pastes arrive whole.
- Lists: `/` filters. Settings: `Tab` next group, `←`/`→` change a value, `Enter` edit, `R` reset.


This project uses [Gradle](https://gradle.org/).
To build and run the application, use the *Gradle* tool window by clicking the Gradle icon in the right-hand toolbar,
or run it directly from the terminal:

* Run `./gradlew run` to build and run the application.
* Run `./gradlew build` to only build the application.
* Run `./gradlew check` to run all checks, including tests.
* Run `./gradlew clean` to clean all build outputs.

Note the usage of the Gradle Wrapper (`./gradlew`).
This is the suggested way to use Gradle in production projects.

[Learn more about the Gradle Wrapper](https://docs.gradle.org/current/userguide/gradle_wrapper.html).

[Learn more about Gradle tasks](https://docs.gradle.org/current/userguide/command_line_interface.html#common_tasks).

This project follows the suggested multi-module setup and consists of the `app` and `utils` subprojects.
The shared build logic was extracted to a convention plugin located in `buildSrc`.

This project uses a version catalog (see `gradle/libs.versions.toml`) to declare and version dependencies
and both a build cache and a configuration cache (see `gradle.properties`).

## Documentation

Architecture, features, module maps, the tool loop, data/config and contributor rules are in [`docs/`](docs/README.md)
(written to be read by AI coding agents as well as people).

# glimmer-app

A standalone example app for [glimmer](https://github.com/jolt-lang/glimmer) — a reagent-style reactive
GUI toolkit for the [Jolt](https://github.com/jolt-lang/jolt) Clojure dialect —
rendering through its GTK4 backend,
[glimmer-gtk](https://github.com/jolt-lang/glimmer-gtk). It exercises the whole feature set in one cohesive app: a reactive task
board.

## What it showcases

- **reactive atom** — one `atom` holds the entire board (tasks, filter, sort
  flag, draft, next id); it's the single source of truth for a mounted tree.
- **cursors** — writable lenses over `[:draft]`, `[:filter]`, and
  `[:sort-done-last]`; writing a cursor updates the root atom and everything
  derived from it.
- **reactions** — read-only derived cells: `remaining`, `done-count`, and the
  `visible` task list (depends on the filter and sort cells at once).
- **Form-1 components** (`app.widgets`) — `filter-bar`, `task-row`,
  `command-bar`; plain functions returning hiccup.
- **Form-2 root** (`app.core/todo-app`) — builds the reactive board (state,
  cursors, reactions, mutations) on mount, then renders from it. A `defonce`
  atom holds the board data across reloads, so the graph can be rebuilt on
  every save while your todos carry over.
- **every event kind** — `:on-change` and `:on-activate` (entry), `:on-click`
  (buttons), `:on-toggled` (checkbutton).
- **keyed list rendering** driven by a reaction — each row is keyed by task id,
  so adding, deleting, reordering (sort), and filtering reuse the right widgets
  instead of recreating by position.
- **interactive rows** — every row has its own toggle checkbox and delete button
  whose handlers close over the task id (not a list index), plus bulk mutations
  (`complete all` / `mark all active`, `clear completed`) and live counts.

## Layout

```
glimmer-app/
├── deps.edn             ; glimmer + glimmer-gtk git deps (source + GTK4 native libs)
└── src/app/
    ├── core.clj         ; Form-2 root: state, cursors, reactions, mutations, run
    └── widgets.clj      ; Form-1 reusable components
```

## Run it

```sh
jolt -M:run        # or: jolt start
```

This opens the window and blocks until you close it.

## Develop it live with jolt watch

```sh
jolt watch -m app.core    # or: jolt dev
```

This opens the window and watches `src/`. Edit `app/core.clj` or
`app/widgets.clj` and save; jolt reloads the changed namespaces and calls
`app.core/after-ns-reload`, which re-mounts the root in the same window. Your
todos stay put: `board` (`defonce`) keeps the data across reloads, while the
reactive graph and components are rebuilt from the new code on every mount. A
file that doesn't read is reported in the terminal and the window keeps running
the old code; save a fix and it updates.

## Develop it live from your editor

You can also start an nREPL server and connect your editor (Calva, CIDER,
Cursive):

```sh
jolt nrepl-server        # writes .nrepl-port; ^C to stop
```

Then evaluate `(app.core/-main)` to open the window. The eval returns right away
and the window keeps running, so you can keep working in the same session.

Two kinds of edits show up live, both in the same window:

- **State**, the reagent way: mutate a ratom (`(swap! ...)` / `(reset! ...)`) and
  the parts of the UI that deref it re-render.
- **Code**: redefine a component (or reaction, cursor, mutation) and then call
  `(glimmer.core/reload! app.core/todo-app)` to rebuild the tree and reactive
  graph in place. Your current todos survive because they live in `board`.

The GUI runs on the process main thread while reloads and your evaluations run
on worker threads. glimmer marshals every re-render and `reload!` back onto the
main loop for you, since GTK (and AppKit on macOS) reject widget mutation off
the main thread.

## Build a standalone binary

```sh
jolt build -m app.core
./target/release/glimmer-app
```

The binary loads the GTK4/glib shared libraries at startup; they must be
installed (Homebrew on macOS: `brew install gtk4`).

## Design note

Task rows are keyed by task id (`[task-row {:key id} ...]`). glimmer's reconciler
matches keyed children by identity rather than position, so a row's widgets and
its once-wired signals follow the same task as the list is added to, deleted
from, reordered (the done-last sort), or filtered. That's what lets each row own
a toggle and delete handler bound to its id without ever capturing a stale index.
Signals are still wired once at mount; the handlers close over the id and the
root atom (stable), never over a position or a value. See glimmer's README for
how keyed reconciliation works.

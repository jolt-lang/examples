# markdown-gui

Post markdown to an HTTP endpoint and it is drawn as a native GUI. What the
user fills in and submits comes back to the server and is logged to the
console.

The page is a markdown document: prose for the words, and tags for the things
you can touch — a form, its fields, its button. The same document is drawn by
either GTK4 (`jolt gui`) or in the terminal (`jolt tui`); the server decides
how, the client just draws what it is sent and sends the input back.

```markdown
# Profile

Tell us a little about yourself, then press **Send**.

<form id="profile">
<input bind="name" label="Name" placeholder="Your name" />
<checkbox bind="subscribe">Subscribe to the newsletter</checkbox>
<button submit>Send</button>
</form>
```

## Quick start

```sh
jolt gui                       # start the server and open the window on it
jolt serve --responses r.jsonl # server alone, responses also appended to a file
jolt tui                       # the same page in the terminal

# in another terminal: replace what the window shows
curl -X POST --data-binary @examples/profile.md http://localhost:3000/

# or run the server on its own, and draw from another process
jolt serve
jolt -M:gtk http://localhost:3000/
jolt -M:tui http://localhost:3000/
```

Type a name, tick the checkbox, press **Send**. The server's console prints one
JSON object for the response:

```json
{"n":1,"form":"profile","at":"15:43:54","revision":1,"response":{"name":"Ada","subscribe":true}}
```

the window gains a line under the form (`Submitted once, at 15:43:54`), and the
same record is kept at `GET /responses` (and, with `--responses FILE`, appended
to that file as a JSON line).

`jolt gui` and `jolt tui` start the server in their own process on port 3000
(`--port N`, or `PORT`); if something is already listening there they draw
that server instead. Pass a URL to draw a server elsewhere. Other flags:
`--width`, `--height`, `--auto-quit-ms`, `--responses FILE`.

## Sending a document

The markdown is the request body of `POST /` (or `PUT /`):

```sh
# a file from this repo: profile.md, counter.md, widgets.md
curl -X POST --data-binary @examples/profile.md http://localhost:3000/
# => {"revision":1,"title":"Profile","warnings":[]}

# inline, by heredoc
curl -X POST -H 'Content-Type: text/markdown' --data-binary @- http://localhost:3000/ <<'EOF'
# Hello

Press the button:

<form id="hello">
<input bind="name" label="Name" placeholder="Your name" />
<checkbox bind="ok">Nice to meet you</checkbox>
<button submit>Send</button>
</form>
EOF

# or as JSON
curl -X POST -H 'Content-Type: application/json' \
  -d '{"markdown":"# Hello\n\n**bold** text"}' \
  http://localhost:3000/

# read the current document back
curl http://localhost:3000/

# submit a form the way the GUI does, then read the responses
curl -X POST -H 'datastar-request: true' -H 'Content-Type: application/json' \
  -d '{"name":"Ada","ok":true}' 'http://localhost:3000/submit?form=hello'
curl http://localhost:3000/responses

# follow the page as the client does: its data, streamed as SSE
curl -N 'http://localhost:3000/?datastar-sse=true&datastar-selector=%23app&datastar-mode=outer'
```

Use `--data-binary` (not `-d`) for a body whose newlines matter — `-d` strips
them. The `Content-Type` header is optional for markdown bodies; only
`application/json` is read differently (as `{"markdown": "…"}`).

## How it works

```
 POST /  markdown ──▶ jotdown ──▶ glimmer hiccup ──▶ glimmer-datastar ──SSE──▶ glimmer-datastar-client ──▶ GTK4 / terminal
                                           ▲                                                                      │
                                           │                                                              user types, clicks
                                      server state ◀──────────────── POST /submit (the form's signals) ◀────────────┘
                                           │
                                     logs the submission
```

- **jotdown** reads the markdown (CommonMark, GitHub's extensions, and the
  Generative Markdown widgets below) into a tree.
- **markdown-gui.render** turns that tree into glimmer hiccup carrying
  Datastar attributes: every element has an id, fields are bound to signals,
  the submit button posts them.
- **glimmer-datastar** (on **ring-chez-adapter**) streams the page as JSON
  hiccup in `datastar-patch-elements` events and re-renders it whenever the
  document or a submission changes — post a new document and every open window
  redraws in place, keeping what was typed (signals outlive the elements).
- **glimmer-datastar-client** draws the page with **glimmer-gtk** or
  **glimmer-tui** and sends signals back on actions.

The server renders for the backend the client says it draws with
(`x-markdown-gui-backend: gtk` or `tui`): GTK gets Pango markup and pixel
spacing, the terminal gets wrapped text, `:bold` labels and cell spacing.

## HTTP API

| Request | What it does |
|---|---|
| `POST /` or `PUT /` | The body is the document, as markdown (or JSON `{"markdown": "…"}`). Replaces the current one; returns `{"revision": n, "title": "…", "warnings": […]}`. Anything the page could not draw is in `warnings` and on the console. |
| `GET /` | The current markdown. With `?datastar-sse=true&datastar-selector=%23app&datastar-mode=outer` (what the client asks for): the page, streamed. |
| `POST /submit?form=<key>` | A Datastar action: the JSON body holds the form's signals. Records the response (below), answers `204`. |
| `GET /responses` | Every response so far, as a JSON array. |
| anything else | `404`. |

The server starts on the welcome document (`resources/markdown-gui/welcome.md`).

## Responses

A response is one JSON object:

```json
{"n": 1,
 "form": "order",
 "at": "15:43:54",
 "revision": 2,
 "response": {"qty": 3, "size": "l", "heat": 10, "gift": true}}
```

- `n` counts the submissions, `form` is the form's key (its `id`, or `title`,
  or first field), `at` is the server's time, `revision` is which version of the
  document was answered.
- `response` holds the fields under the names the document gave them, nested
  where the names are (`bind="langs.el"` is `{"langs": {"el": true}}`), and only
  the fields of the form that was submitted.

Each response is

- printed to the console as one JSON line (so `jolt serve > responses.jsonl` or
  a pipe works),
- kept in memory and served at `GET /responses`,
- appended to a file with `--responses FILE` (`jolt serve --responses
  responses.jsonl`, `jolt gui --responses responses.jsonl`),
- handed to `:on-submit` when the server is embedded as a library.

## Writing a page

Ordinary markdown: headings, paragraphs, emphasis, code, links, lists, task
lists, tables, code blocks, quotes, rules, and the reply forms — `> [!NOTE]`
callouts, `[!STEPS]`, `[!TABS]`, `[!STATS]`, `[!PROS]`, `[!CONS]`,
`[!DETAILS]`, `[!SOURCES]` — each a titled frame around what it holds.

Widgets are tags. A widget that holds text (`<checkbox>`, `<button>`,
`<card>`, `<radio>`) takes it between its tags; a widget that holds nothing
(`<input>`, `<slider>`, `<switch>`, `<state>`, `<let>`, `<divider>`,
`<metric>`) ends itself with `/>` and takes its label as an attribute.

| Widget | Draws |
|---|---|
| `<form id="…" title="…" action="/submit">` | a frame around its fields; its submit buttons post them |
| `<input bind="name" label="Name" placeholder="…" value="…" />` | a text entry |
| `<input type="number" bind="qty" min=1 max=5 value=1 />` | a stepper (− value +) |
| `<textarea bind="bio" label="Bio" />` | a text entry (the backends have single-line entries) |
| `<checkbox bind="ok" checked>Agree</checkbox>` | a checkbox; its signal is `true`/`false` |
| `<checkbox bind="langs" value="el">Greek</checkbox>` | one option of a set; its signal is `langs.el` |
| `<switch bind="gift" label="Gift wrap" />` | a checkbox |
| `<radio-group bind="size" label="Size" value="s">` + `<radio value="s">Small</radio>` | one checkbox per option; the signal holds the chosen value |
| `<select bind="flavour" label="Flavour">` + `<option value="mint">Mint</option>` | the same, as a group of options |
| `<slider bind="heat" min=0 max=10 label="Heat" />` | a stepper within its range; the signal is a number |
| `<button submit>Send</button>` | posts its form's signals (or every signal outside a form) |
| `<button onpress={set(count, count + 1)}>+1</button>` | runs an expression |
| `<row>`, `<column>`, `<card title="…">`, `<divider />` | layout: side by side, stacked, a titled frame, a rule |
| `<metric label="Big" value={count} />` | a label beside the value of an expression |
| `<state count={1} name="Ann" />` | starts signals on the enclosing container |
| `<let total={count * step} />` | a computed signal on the enclosing container |
| `<badge color=green>online</badge>`, `[word]{.blue}` | coloured (and bold) words in a line |

A form's `id` names it in the log (`form=profile`) and its submit URL
(`/submit?form=profile`); without one it is named after its `title` or first
field. Each submit button posts only its own form's fields. `<form
action="/elsewhere">` posts there instead; `<form onsubmit={send("Profile", {
name, age })}>` names the form and the fields it sends.

### Expressions

`{expression}`, `onpress={…}`, `onsubmit={…}`, `<let>` and `<state>` take
expressions in a JavaScript-flavoured syntax, translated to the EDN the
client evaluates (`markdown-gui.expr`):

```markdown
<card>
<state count={1} step={2} />
<let total={count * step} />

<row>
<button onpress={set(count, count + 1)}>+1</button>
<button onpress={set(count, 1)}>reset</button>
</row>

Count: {count}, total: {total}

{#if count > 3}
<metric label="Big" value={count} />
{:else}
<metric label="Small" value={count} />
{/if}
</card>
```

A name is a signal (`count` is `$count`; `user.name` is `$user.name`).
Operators: `+ - * / %`, `> < >= <=`, `== === != !==`, `&& || !`, `? :`;
`+` joins when text is added on either side. Calls may use what the client
has (`str`, `round`, `max`, `includes?`, `upper-case`, `get`, `assoc`, …), a
few JavaScript spellings (`Math.round`, `String(…)`, `parseInt(…)`,
`s.includes("x")`, `xs.length`), and the actions `set`/`toggle` and
`send(name, { fields })`. Values (`{…}`) exist inside a component or a block
of logic — elsewhere a brace is a character, as in flowdown.

What cannot be drawn is not fatal: the page is still made, the offending text
is shown as written, and the reason is reported in `warnings` (and printed to
the console when the document is posted).

Not supported yet: `{#each …}` blocks (the client cannot repeat elements — the
block is skipped with a warning), images (shown as their alt text), and
multi-line text entries.

## Library

```clojure
(require '[markdown-gui.render :as render]
         '[markdown-gui.server :as server]
         '[markdown-gui.client :as client])

(render/render "# Hi\n\n<form id=\"f\"><input bind=\"name\" /><button submit>Go</button></form>"
               {:backend :gtk})          ; => glimmer hiccup
(render/analyze markdown {:backend :tui :status {"f" "Submitted once, at 09:00:00"}})
;; => {:page hiccup, :title "Hi", :warnings []}

(def srv (server/start! {:port 0 :markdown "# Hi" :on-submit prn
                         :responses-file "responses.jsonl"}))
;; => {:server … :port 34567 :state (ratom/atom …) :handler … :stop! (fn [])}
(server/stop! srv)
```

`server/app` is the ring handler without a server: `:state` (see
`server/new-state`), `:on-submit` (a fn of the response record, `print-submission`
— one JSON line — unless given), `:responses-file`. Its state is a glimmer
ratom, so `(reset! (:state srv) …)` redraws every open page too, and the
responses so far are `(:responses @(:state srv))`. `server/wire` is the
signals-to-wire-names conversion the record's `response` is made with.

## Layout

```
src/markdown_gui/
  expr.clj     Generative Markdown expressions → client EDN
  render.clj   markdown tree → glimmer hiccup with Datastar attributes
  server.clj   routes, state, SSE page, submission log
  client.clj   the datastar client (JSON codec), backend header
  window.clj   shared by the two entries: args, server or URL, ui/run
  gtk.clj      the window on GTK4        (jolt -M:gtk)
  tui.clj      the window in the terminal (jolt -M:tui)
test/markdown_gui/
  expr_test.clj render_test.clj widgets_test.clj logic_test.clj
  server_test.clj e2e_test.clj (real HTTP, in-memory backend) test_backend.clj
resources/markdown-gui/welcome.md   the document the server starts on
examples/profile.md counter.md     documents to post (counter.md shows the widgets working on their own)
```

## Tasks

```sh
jolt test          # every test namespace
jolt serve         # the server alone
jolt gui           # GTK window (starts the server unless a URL is given)
jolt tui           # terminal window
jolt dist          # target/markdown-gui-server and target/markdown-gui-gtk
```

GTK4 is needed for `jolt gui` (`brew install gtk4`); the server, the terminal
window and the tests need neither.

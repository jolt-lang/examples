# watch-example

A small web server built for `jolt watch`. Run it, edit any file under `src/`,
save, and the running server picks up the change: no REPL, no restart.

```
jolt watch -m app.system     # or: jolt dev
curl localhost:3000          # Hello, visitor #1
```

Now change the greeting in `src/app/handler.clj` and save. The terminal says

```
jolt watch: reloaded app.handler app.system
```

and the next `curl` answers with the new text. The visit count carries on from
where it was, and the server never closed its socket.

## How it fits together

The program is an [Integrant](https://github.com/weavejester/integrant) system
of three components, declared in `src/app/system.clj`:

```clojure
(def config
  {:app/counter {:start 0}
   :app/handler {:counter (ig/ref :app/counter)}
   :app/server  {:port 3000 :handler (ig/ref :app/handler)}})
```

The code that serves a request holds no state of its own. The visit count is an
atom the counter component creates, and the handler gets it as an argument. The
only var that holds state is `system`, a `defonce`, so reloading its namespace
keeps it.

`jolt watch` reloads a changed namespace and every namespace that depends on
it. `app.system` requires all the components, so any change reloads it last,
and its `after-ns-reload` hook restarts the system on the new code:

1. `ig/suspend!` the running system.
2. `ig/resume` it from `config`. Each component either carries its state
   over or is built again:
   - the counter keeps its atom when its config is unchanged
     (`app/counter.clj`);
   - the server keeps its socket and swaps in the new handler when the port is
     unchanged (`app/server.clj`);
   - the handler has no resume method, so Integrant builds it again from the
     new code.

Change the port in `config` and the old server is stopped and a new one
starts. Change `:start` and the count starts over.

## When something breaks

A file that doesn't read is reported, and the server keeps running the code it
had:

```
jolt watch: Failed to read ./src/app/handler.clj
java.lang.RuntimeException: Unmatched delimiter: ]
```

A component that throws while starting takes the system down, with the error
reported. `build` in `app/system.clj` halts every part that did start, along
with any part of the old system that was never resumed, so nothing is left
holding the port. Save a fix and the system starts again.

## Without watch

```
jolt run -m app.system       # or: jolt serve
```

runs the same system once, with no reloading.

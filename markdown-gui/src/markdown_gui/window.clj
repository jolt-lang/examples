(ns markdown-gui.window
  "What the `gtk` and `tui` entries share: the server found or started, the
  client connected, and the page drawn until the window closes."
  (:require [clojure.string :as str]
            [glimmer.core :as ui]
            [markdown-gui.client :as client]
            [markdown-gui.server :as server]))

(def ^:private number-flags
  "The options a run takes, each followed by a number."
  {"--port" :port "--width" :width "--height" :height "--auto-quit-ms" :auto-quit-ms})

(def ^:private string-flags
  "The options a run takes, each followed by a word."
  {"--responses" :responses})

(defn parse-args
  "`args` (`a url`, `--port 3000`, `--responses responses.jsonl`, …) as options
  over `defaults`."
  [args defaults]
  (loop [args (seq args) opts defaults]
    (if-let [a (first args)]
      (cond
        (number-flags a) (recur (nnext args) (assoc opts (number-flags a) (parse-long (second args))))
        (string-flags a) (recur (nnext args) (assoc opts (string-flags a) (second args)))
        (str/starts-with? a "http") (recur (next args) (assoc opts :url a))
        :else (recur (next args) opts))
      opts)))

(defn- serve
  "The server to draw: the one at `:url`, or one started in this process on
  `:port`; when that port is taken, a server is there already."
  [{:keys [url port responses]}]
  (if url
    {:url url}
    (try
      (let [{:keys [port stop!]} (server/start! {:port port :responses-file responses})]
        (println (str "markdown-gui: serving http://localhost:" port
                    (when responses (str ", responses appended to " responses))))
        {:url (str "http://127.0.0.1:" port "/") :stop! stop!})
      (catch Exception _
        (println (str "markdown-gui: drawing the server already on port " port))
        {:url (str "http://127.0.0.1:" port "/")}))))

(defn open!
  "Draw the page of the server at `:url`: started in this process on `:port`
  unless `:url` says where it is or the port is taken. The client draws `:root`
  with `:backend` and the glimmer backend the app has required; `:run` holds
  what `glimmer.core/run` is given for the window (`:auto-quit-ms` is added when
  given). Returns when the window closes, having stopped the server it started."
  [{:keys [backend root run auto-quit-ms] :as opts}]
  (let [{:keys [url stop!]} (serve opts)
        c (client/make {:url url :backend backend :root root})
        run (cond-> run auto-quit-ms (assoc :auto-quit-ms auto-quit-ms))]
    (println (str "markdown-gui: " url))
    (client/connect! c)
    (try
      (apply ui/run (fn [] (client/view c)) (mapcat identity run))
      (finally (when stop! (stop!))))))

(ns markdown-gui.server
  "The HTTP side: the document it is given, the page a client draws, and what a
  submitted form sends back.

      POST /         the document, as markdown in the body (or JSON
                     `{\"markdown\": …}`), replacing the one before; every page
                     open on it is redrawn
      GET  /         the document as it stands; over SSE (what the client asks
                     for with `datastar-sse=true`), its page as JSON hiccup,
                     sent again whenever the document or a submission changes
      POST /submit   a form the user submitted, as the client posts it: the
                     form's signals, which go to `:on-submit`

  The client says which backend it draws with (`x-markdown-gui-backend`) and
  the page is laid out for it.

      (def app (markdown-gui.server/app {:state (markdown-gui.server/new-state md)}))
      (ring-chez.adapter/run-server app {:port 3000 :strategy :fibers})"
  (:require [clojure.data.json :as json]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.walk :as walk]
            [glimmer.ratom :as ratom]
            [jolt.datastar.core :as datastar]
            [jolt.host]
            [markdown-gui.render :as render]
            [ring-chez.adapter :as adapter]))

(def ^:private backend-header "x-markdown-gui-backend")
(def ^:private width-header "x-markdown-gui-width")

(def welcome-path
  "The document a server starts on, on the classpath."
  "markdown-gui/welcome.md")

;; ---- the document -----------------------------------------------------------------

(defn new-state
  "What the server holds: the document, in a glimmer ratom so that the pages
  open on it re-render when it changes; how many documents and submissions
  there have been; and of each form, how often it was submitted and when."
  [markdown]
  (ratom/atom {:markdown (str markdown) :revision 0 :count 0 :submissions {} :responses []}))

(defn welcome
  "The document a server starts on."
  []
  (or (some-> (io/resource welcome-path) slurp) ""))

(defn- backend-of
  "The backend the client says it draws with, or `:generic` when it says none
  or one that is not known."
  [headers]
  (let [said (keyword (or (get headers backend-header) "generic"))]
    (if (render/backend? said) said :generic)))

(defn- status-lines
  "For each form submitted to, the line drawn under it."
  [submissions]
  (into {} (map (fn [[form {:keys [count at]}]]
                  [form (if (= 1 count)
                          (str "Submitted once, at " at)
                          (str "Submitted " count " times, last at " at))]))
        submissions))

(defn- render-opts
  [state headers]
  {:backend (backend-of headers)
   :width (or (some-> (get headers width-header) parse-long) 100)
   :status (status-lines (:submissions @state))})

;; ---- reading a request --------------------------------------------------------------

(defn- posted-markdown
  "The document a request carries, as it is: markdown in the body, or JSON
  naming it."
  [{:keys [headers body]}]
  (let [text (or (some-> body slurp) "")]
    (if (str/includes? (or (get headers "content-type") "") "application/json")
      (or (some-> (try (json/read-str text) (catch Exception _ nil)) (get "markdown") str) "")
      text)))

(defn- query-param
  "The value of `k` in the request's query string, percent-decoded."
  [{:keys [query-string]} k]
  (when-let [v (some->> query-string
                        (re-seq #"[^&]+")
                        (some #(when (str/starts-with? % (str k "=")) (subs % (inc (count k))))))]
    (java.net.URLDecoder/decode v "UTF-8")))

(defn- json-response
  [status data]
  {:status status
   :headers {"Content-Type" "application/json; charset=utf-8"}
   :body (json/write-str data)})

;; ---- what a submission is ---------------------------------------------------------------

(defn wire
  "`signals` under the names the document gave them: nested maps with string
  keys, ready as JSON (`:likes-it` is `likes-it`; `langs.el` is
  `{\"langs\" {\"el\" true}}`)."
  [signals]
  (walk/postwalk
   (fn [x]
     (if (map? x)
       (into {} (map (fn [[k v]] [(if (keyword? k) (datastar/signal-name k) (str k)) v])) x)
       x))
   signals))

(defn- append-response!
  "Add `record` to the responses file, one JSON object a line, when there is one."
  [file record]
  (when file
    (spit file (str (json/write-str record) "\n") :append true)))

;; ---- the routes ----------------------------------------------------------------------

(defn- set-document!
  [state req]
  (let [markdown (posted-markdown req)
        {:keys [title warnings]} (render/analyze markdown (render-opts state (:headers req)))
        after (swap! state (fn [s] (-> s
                                       (assoc :markdown markdown :title title :warnings warnings)
                                       (update :revision inc))))]
    (doseq [w warnings] (println "markdown-gui:" w))
    (json-response 200 {:revision (:revision after) :title title :warnings warnings})))

(defn- page
  "The page over SSE: glimmer-datastar renders it under the document's watcher
  and sends it again when the document or a submission changes."
  [state headers]
  {:status 200 :body (json/write-str (:page (render/analyze (:markdown @state) (render-opts state headers))))})

(defn- submit!
  [state on-submit responses-file req]
  (if-let [signals (:jolt.datastar/signals req)]
    (let [form (query-param req "form")
          at (subs (str (java.time.LocalTime/now)) 0 8)
          n (inc (:count @state))
          record {:n n
                  :form form
                  :at at
                  :revision (:revision @state)
                  :response (wire signals)}]
      (swap! state (fn [s]
                     (-> s
                         (assoc :count n)
                         (update :responses (fnil conj []) record)
                         (update-in [:submissions (or form "_")]
                                    (fn [{:keys [count]}] {:count (inc (or count 0)) :at at})))))
      (append-response! responses-file record)
      (on-submit record)
      {:status 204})
    {:status 400 :body "expected a datastar request"}))

(defn print-submission
  "Say a submission on the console: one JSON object on a line."
  [record]
  (println (json/write-str record)))

(defn app
  "The handler. `:state` is the document (`new-state`); `:on-submit` is a fn
  told of each submission: a record of `:n` (how many came before it), `:form`,
  `:at` (the time), `:revision` (of the document that was answered) and
  `:response` (its fields, see `wire`); `:responses-file`, when given, has each
  record appended to it as a JSON line. It carries the render loop of its pages
  (`stop!` stops it)."
  [{:keys [state on-submit responses-file tick-ms] :or {on-submit print-submission tick-ms 15}}]
  (let [scheduler (datastar/scheduler {:tick-ms tick-ms})]
    (with-meta
     (datastar/wrap-datastar
      (fn [{:keys [request-method uri headers] :as req}]
     (case [request-method uri]
       ([:post "/"] [:put "/"]) (set-document! state req)
       [:get "/"] (if (:jolt.datastar/sse-request req)
                    (page state headers)
                    {:status 200
                     :headers {"Content-Type" "text/markdown; charset=utf-8"}
                     :body (:markdown @state)})
        [:get "/responses"] (json-response 200 (:responses @state))
        [:post "/submit"] (submit! state on-submit responses-file req)
        {:status 404 :body "not found"}))
      {:scheduler scheduler})
     {::scheduler scheduler})))

;; ---- running --------------------------------------------------------------------------------------------------

(defn stop!
  "Stop `app`: its server and the render loop of the pages open on it."
  [{:keys [server handler]}]
  (some-> handler meta ::scheduler datastar/stop!)
  (some-> server adapter/stop-server))

(defn start!
  "The server, listening on `:port` (0 for a free one) and holding `:markdown`
  (the welcome document unless given); each submission goes to `:on-submit` and
  is appended to `:responses-file` when given. Returns `{:server … :port …
  :state … :handler … :stop! (fn [])}`."
  [{:keys [port markdown on-submit responses-file]
    :or {port 3000 markdown (welcome) on-submit print-submission}}]
  (let [state (new-state markdown)
        handler (app {:state state :on-submit on-submit :responses-file responses-file})
        server (adapter/run-server handler {:port port :strategy :fibers})]
    {:server server
     :port (:port server)
     :state state
     :handler handler
     :stop! (fn [] (stop! {:server server :handler handler}))}))

(defn- option
  "The value after `flag` in `args`, or nil."
  [args flag]
  (second (drop-while #(not= flag %) args)))

(defn -main
  "Run the server: `jolt -m markdown-gui.server [port] [--port N] [--responses
  FILE]`; the port is also `PORT` in the environment, 3000 otherwise. Each
  submission is one JSON line on the console, in `FILE` when given, and at
  `GET /responses`."
  [& args]
  (jolt.host/block-sigint)
  (let [port (or (some-> (option args "--port") parse-long)
                 (some-> (some args) parse-long)
                 (some-> (System/getenv "PORT") parse-long)
                 3000)
        responses (option args "--responses")
        {:keys [stop!]} (start! {:port port :responses-file responses})]
    (println (str "markdown-gui on http://localhost:" port))
    (println (str "POST a document to /; responses at /responses"
                  (when responses (str " and appended to " responses)) "."))
    (println "Draw the page with `jolt gui` or `jolt tui`.")
    (jolt.host/add-shutdown-hook stop!)
    (jolt.host/park-until-interrupt)))

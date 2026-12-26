(ns markdown-gui.client
  "The thin client: the page the server streams, drawn by whichever glimmer
  backend the app has required, and the input it sends back.

      (require '[glimmer-gtk.core])               ; or glimmer-tui.core
      (def c (client/make {:url \"http://localhost:3000/\" :backend \"gtk\"
                           :root [:scrolled {:id \"page\"}
                                  [:vbox {:id \"app\"} [:label \"connecting…\"]]]}))
      (client/connect! c)
      (glimmer.core/run (fn [] (client/view c)) :title \"markdown-gui\")

  The page replaces the element whose id is `page-id`; until it arrives, `:root`
  is drawn as it is. What the user fills in is kept in signals, so it survives
  the page being sent again, and is what a submit button posts."
  (:require [clojure.string :as str]
            [glimmer.core :as ui]
            [jolt.datastar.client :as ds]
            [jolt.datastar.client.codec :as codec]))

(def page-id
  "The id of the element the page replaces, on the server as here."
  "app")

(def ^:private backend-header "x-markdown-gui-backend")
(def ^:private width-header "x-markdown-gui-width")

(defn page-url
  "The server's URL as the client asks for it: the stream of the page, which
  replaces `#app` from the start."
  [url]
  (str url (if (str/includes? url "?") "&" "?")
       "datastar-sse=true&datastar-selector=%23" page-id "&datastar-mode=outer"))

(defn make
  "A datastar client for the server at `:url`, saying it draws with `:backend`
  (a `markdown-gui.render` backend) on `:width` cells. `:root` is drawn until
  the page arrives and holds an element with the id `page-id`; `:on-ui` and
  `:on-error` are the client's own. The stream is reopened should it end."
  [{:keys [url backend width on-ui on-error] :as opts}]
  (ds/client
   {:url (page-url url)
    :codec codec/json
    :headers (cond-> {backend-header (name (or backend :generic))}
               (some? width) (assoc width-header (str width)))
    :root (:root opts)
    :retry :always
    :on-ui (or on-ui ui/on-gui)
    :on-error (or on-error
                  (fn [e _]
                    (binding [*out* *err*]
                      (println "markdown-gui:" (ex-message e)))))}))

(defn connect!
  "Ask for the page and keep it up to date."
  [c]
  (ds/connect! c))

(defn view
  "The page as glimmer hiccup, for `glimmer.core/run`."
  [c]
  (ds/view c))

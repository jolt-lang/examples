(ns markdown-gui.tui
  "The page in the terminal.

      jolt -M:tui [url] [--port 3000] [--responses FILE]

  Without a `url` the server is started in this process, on `--port` (or
  `PORT`, or 3000) and drawn; when that port is taken a server is listening
  there already and that one is drawn. Tab moves between the fields, Enter
  presses a button, ctrl-c quits."
  (:require [glimmer-tui.core]
            [markdown-gui.client :as client]
            [markdown-gui.window :as window]))

(defn -main [& args]
  (window/open!
   (window/parse-args args
                      {:backend "tui"
                       :port (or (some-> (System/getenv "PORT") parse-long) 3000)
                       :root [:scroll {:id "page" :orientation :both}
                              [:vbox {:id client/page-id :margin 1 :spacing 1}
                               [:label {:label "connecting…"}]]]
                       :run {}}))
  ;; The window is closed and what it started is stopped; the process ends here,
  ;; as the client's connection would otherwise keep it alive.
  (System/exit 0))

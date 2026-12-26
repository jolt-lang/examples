(ns markdown-gui.gtk
  "The page in a window, on GTK4.

      jolt -M:gtk [url] [--port 3000] [--width 900] [--height 700] [--auto-quit-ms N] [--responses FILE]

  Without a `url` the server is started in this process, on `--port` (or
  `PORT`, or 3000) and drawn; when that port is taken a server is listening
  there already and that one is drawn."
  (:require [glimmer-gtk.core]
            [markdown-gui.client :as client]
            [markdown-gui.window :as window]))

(defn -main [& args]
  (window/open!
   (window/parse-args args
                      {:backend "gtk"
                       :port (or (some-> (System/getenv "PORT") parse-long) 3000)
                       :root [:scrolled {:id "page"}
                              [:vbox {:id client/page-id :margin 16 :spacing 10}
                               [:label {:label "connecting…"}]]]
                       :run {:title "markdown-gui" :width 900 :height 700}}))
  ;; The window is closed and what it started is stopped; the process ends here,
  ;; as the client's connection would otherwise keep it alive.
  (System/exit 0))

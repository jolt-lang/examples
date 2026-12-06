(ns app.server
  (:require [integrant.core :as ig]
            [ring-chez.adapter :as adapter]))

(defmethod ig/init-key :app/server [_ {:keys [handler port]}]
  (let [server (adapter/run-server handler {:port port})]
    (println (str "listening on http://127.0.0.1:" (:port server)))
    server))

(defmethod ig/halt-key! :app/server [_ server]
  (adapter/stop-server server))

;; Suspending leaves the socket open. Resuming on the same port points the
;; running server at the new handler, so a restart never drops a connection;
;; a new port means a new server.
(defmethod ig/suspend-key! :app/server [_ _server])

(defmethod ig/resume-key :app/server [k opts old-opts server]
  (if (= (:port opts) (:port old-opts))
    (adapter/swap-handler! server (:handler opts))
    (do (ig/halt-key! k server)
        (ig/init-key k opts))))

(ns app.handler
  (:require [app.counter :as counter]
            [integrant.core :as ig]))

(defn page [n]
  (str "Hello, visitor #" n "\n"))

(defn handle [counter _request]
  {:status 200
   :headers {"Content-Type" "text/plain"}
   :body (page (counter/visit! counter))})

(defmethod ig/init-key :app/handler [_ {:keys [counter]}]
  (fn [request] (handle counter request)))

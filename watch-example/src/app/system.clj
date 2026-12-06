(ns app.system
  (:require [app.counter]
            [app.handler]
            [app.server]
            [integrant.core :as ig]))

(def config
  {:app/counter {:start 0}
   :app/handler {:counter (ig/ref :app/counter)}
   :app/server  {:port 3000 :handler (ig/ref :app/handler)}})

;; The running system. defonce keeps it when this namespace is reloaded, so the
;; reload hook below can find the old system and replace it.
(defonce system (atom nil))

;; A failed start leaves the part of the system it did build in the
;; exception's data. Halt that, and whatever of the old system it never got to
;; resume, so nothing is left holding a port, then rethrow.
(defn- build [f old]
  (try
    (f)
    (catch clojure.lang.ExceptionInfo e
      (let [built (:system (ex-data e))]
        (some-> built ig/halt!)
        (doseq [[k v] old :when (not (contains? built k))]
          (ig/halt-key! k v)))
      (throw e))))

(defn start! []
  (let [old @system]
    (reset! system nil)
    (reset! system (if old
                     (do (ig/suspend! old)
                         (build #(ig/resume config old) old))
                     (build #(ig/init config) nil)))))

(defn stop! []
  (some-> @system ig/halt!)
  (reset! system nil))

;; jolt watch calls this after it reloads the namespace. This namespace
;; requires every component, so a change to any of them reloads it too, last.
(defn after-ns-reload []
  (start!))

(defn -main [& _]
  (start!)
  (loop [] (Thread/sleep 3600000) (recur)))

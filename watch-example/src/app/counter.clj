(ns app.counter
  (:require [integrant.core :as ig]))

;; The visit count is state, so it lives in the system rather than in a var.
(defmethod ig/init-key :app/counter [_ {:keys [start]}]
  (atom start))

;; A restart keeps the count: resuming with the same config hands back the
;; atom the old system had. A changed config starts a new count.
(defmethod ig/resume-key :app/counter [k opts old-opts counter]
  (if (= opts old-opts)
    counter
    (ig/init-key k opts)))

(defn visit! [counter]
  (swap! counter inc))

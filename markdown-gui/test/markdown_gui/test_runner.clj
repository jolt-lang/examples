(ns markdown-gui.test-runner
  "Entry point for `jolt test`: runs every test namespace and exits non-zero on
  a failure or a namespace that fails to load."
  (:require [clojure.test :as t]))

(def namespaces
  '[markdown-gui.expr-test
    markdown-gui.render-test
    markdown-gui.widgets-test
    markdown-gui.logic-test
    markdown-gui.server-test
    markdown-gui.e2e-test])

(defn -main [& _]
  (let [load-errors (count (for [ns namespaces
                                 :let [e (try (require ns) nil (catch Exception e e))]
                                 :when e]
                             (println "ERROR requiring" ns ":" (ex-message e))))
        results (apply t/run-tests namespaces)
        failed (+ (:fail results 0) (:error results 0) load-errors)]
    (println "----")
    (println "tests:" (:test results 0) "assertions:" (:pass results 0) "passed /" failed "failed")
    (shutdown-agents)
    (when (pos? failed) (System/exit 1))))

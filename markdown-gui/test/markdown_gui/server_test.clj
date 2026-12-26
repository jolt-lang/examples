(ns markdown-gui.server-test
  "The server's routes, called as a handler: the document it is given, the page
  it streams, and what it is told of a submission."
  (:require [clojure.core.async :as async]
            [clojure.data.json :as json]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [markdown-gui.server :as server]))

(defn- system
  "A handler over `markdown`, with what it is told of submissions."
  [markdown]
  (let [submissions (atom [])
        state (server/new-state markdown)]
    {:handler (server/app {:state state :on-submit #(swap! submissions conj %)})
     :state state
     :submissions submissions}))

(defn- request [handler method uri & [opts]]
  (handler (merge {:request-method method :uri uri :headers {}}
                  (when-let [body (:body opts)]
                    {:body (java.io.ByteArrayInputStream. (.getBytes body "UTF-8"))})
                  (select-keys opts [:query-string :headers]))))

(def ^:private stream-query
  "How the client asks for the page: replace #app, from the start."
  "datastar-sse=true&datastar-selector=%23app&datastar-mode=outer")

(defn- open-stream
  "The page's event stream, having read its first frame: [channel frame]."
  [handler & [headers]]
  (let [ch (:body (request handler :get "/" {:query-string stream-query :headers headers}))
        frame (first (async/alts!! [ch (async/timeout 3000)]))]
    [ch frame]))

(def profile-md "# Profile\n\n<form id=\"profile\">\n<input bind=\"name\" label=\"Name\" />\n<button submit>Send</button>\n</form>\n")

;; ---- the document ------------------------------------------------------------------

(deftest a-document-is-accepted
  (let [{:keys [handler state]} (system "")
        response (request handler :post "/" {:body profile-md :headers {"content-type" "text/markdown"}})]
    (is (= 200 (:status response)))
    (is (= {:revision 1 :title "Profile" :warnings []} (json/read-str (:body response) :key-fn keyword)))
    (is (= profile-md (:markdown @state)))))

(deftest a-document-may-come-as-json
  (let [{:keys [handler state]} (system "")]
    (request handler :put "/" {:body (json/write-str {:markdown "# Json\n"})
                             :headers {"content-type" "application/json"}})
    (is (= "# Json\n" (:markdown @state)))))

(deftest the-document-is-read-back
  (let [{:keys [handler]} (system profile-md)
        response (request handler :get "/")]
    (is (= 200 (:status response)))
    (is (= "text/markdown; charset=utf-8" (get (:headers response) "Content-Type")))
    (is (= profile-md (:body response)))))

(deftest what-a-document-gets-wrong-is-reported
  (let [{:keys [handler]} (system "")
        {:keys [warnings]} (json/read-str (:body (request handler :post "/" {:body "<form>\n<input label=\"Name\" />\n</form>\n"})) :key-fn keyword)]
    (is (= 1 (count warnings)))
    (is (re-find #"<input> needs bind" (first warnings)))))

;; ---- the page --------------------------------------------------------------------------

(deftest the-page-is-streamed-to-the-client
  (let [{:keys [handler]} (system profile-md)
        response (request handler :get "/" {:query-string stream-query})]
    (is (= "text/event-stream; charset=utf-8" (get (:headers response) "Content-Type")))
    (let [frame (first (async/alts!! [(:body response) (async/timeout 3000)]))]
      (is (string? frame) "a frame arrived")
      (is (re-find #"^event: datastar-patch-elements" frame))
      (is (re-find #"data: selector #app" frame))
      (is (re-find #"data: mode outer" frame))
      (is (re-find #"data: elements \[\"vbox\",\{\"id\":\"app\"" frame))
      (is (re-find #"\"button\",\{\"id\":\"button-send\"" frame)))))

(deftest the-page-is-drawn-for-the-client-s-backend
  (let [{:keys [handler]} (system "x")]
    (is (re-find #"\"margin\":1" (second (open-stream handler {"x-markdown-gui-backend" "tui"}))))
    (is (re-find #"\"margin\":16" (second (open-stream handler {"x-markdown-gui-backend" "gtk"}))))
    (is (re-find #"\"margin\":4" (second (open-stream handler {}))) "and plainly for a client that says none")))

(deftest a-new-document-is-pushed-to-the-open-page
  (let [{:keys [handler]} (system "# Before\n")
        [ch _] (open-stream handler)
        _ (request handler :post "/" {:body "# After\n"})
        frame (first (async/alts!! [ch (async/timeout 3000)]))]
    (is (re-find #"\"h-after\"" frame))
    (async/close! ch)))

(deftest a-document-sent-again-is-not-resent
  (let [{:keys [handler]} (system "# Same\n")
        [ch _] (open-stream handler)
        _ (request handler :post "/" {:body "# Same\n"})]
    (is (nil? (first (async/alts!! [ch (async/timeout 400)]))) "nothing changed, nothing sent")
    (async/close! ch)))

;; ---- submitting ------------------------------------------------------------------------

(defn- submit [handler signals & [query]]
  (request handler :post "/submit"
           {:body (json/write-str signals)
            :query-string (or query "form=profile")
            :headers {"datastar-request" "true" "content-type" "application/json"}}))

(defn- body-json [response] (json/read-str (:body response)))

(deftest a-submission-is-passed-on-as-structured-data
  (let [{:keys [handler submissions state]} (system profile-md)
        response (submit handler {"name" "Ada" "langs" {"el" true} "likes-it" true})]
    (is (= 204 (:status response)))
    (let [[{:keys [form response n at revision]}] @submissions]
      (is (= "profile" form))
      (is (= {"name" "Ada" "langs" {"el" true} "likes-it" true} response)
          "the fields under the names the document gave them")
      (is (= 1 n))
      (is (= 0 revision))
      (is (re-find #"\d\d:\d\d:\d\d" at)))
    (is (= 1 (get-in @state [:submissions "profile" :count])))))

(deftest a-submission-carries-the-document-revision
  (let [{:keys [handler submissions]} (system "")]
    (request handler :post "/" {:body profile-md})
    (submit handler {"name" "Ada"})
    (is (= 1 (:revision (first @submissions))))))

(deftest each-submission-is-counted-and-kept
  (let [{:keys [handler submissions state]} (system profile-md)]
    (submit handler {"name" "Ada"})
    (submit handler {"name" "Grace"})
    (is (= [1 2] (map :n @submissions)))
    (is (= 2 (get-in @state [:submissions "profile" :count])))
    (let [response (request handler :get "/responses")]
      (is (= 200 (:status response)))
      (is (= "application/json; charset=utf-8" (get (:headers response) "Content-Type")))
      (is (= [{"n" 1 "form" "profile" "response" {"name" "Ada"}}
              {"n" 2 "form" "profile" "response" {"name" "Grace"}}]
             (mapv #(select-keys % ["n" "form" "response"]) (body-json response)))))))

(deftest a-form-s-key-is-read-from-the-query-decoded
  (let [{:keys [handler submissions]} (system profile-md)]
    (submit handler {"name" "Ada"} "form=extra%20note")
    (is (= "extra note" (:form (first @submissions))))))

(deftest a-submission-is-drawn-under-its-form
  (let [{:keys [handler]} (system profile-md)
        [ch _] (open-stream handler)
        _ (submit handler {"name" "Ada"})
        frame (first (async/alts!! [ch (async/timeout 3000)]))]
    (is (re-find #"\"form-profile-status\",\"label\":\"Submitted once, at " frame))
    (async/close! ch)))

(deftest a-submit-that-is-not-from-the-client-is-refused
  (let [{:keys [handler submissions]} (system profile-md)
        response (request handler :post "/submit" {:body "{\"name\":\"x\"}" :headers {"content-type" "application/json"}})]
    (is (= 400 (:status response)))
    (is (empty? @submissions))))

(deftest a-submission-is-one-json-line-on-the-console
  (let [handler (server/app {:state (server/new-state profile-md)})
        said (with-out-str (submit handler {"name" "Ada"}))
        line (json/read-str (str/trim said))]
    (is (= 1 (count (str/split-lines said))) "one line")
    (is (= "profile" (get line "form")))
    (is (= {"name" "Ada"} (get line "response")))
    (is (= 1 (get line "n")))
    (is (= 0 (get line "revision")))
    (is (re-find #"\d\d:\d\d:\d\d" (get line "at")))))

(deftest responses-are-appended-to-a-file
  (let [file (str (java.io.File/createTempFile "markdown-gui" ".jsonl"))
        _ (.delete (java.io.File. file))
        handler (server/app {:state (server/new-state profile-md) :responses-file file :on-submit (fn [_])})]
    (try
      (submit handler {"name" "Ada"})
      (submit handler {"name" "Grace"})
      (let [lines (str/split-lines (slurp file))]
        (is (= 2 (count lines)))
        (is (= [["profile" {"name" "Ada"}] ["profile" {"name" "Grace"}]]
               (mapv (fn [line]
                       (let [record (json/read-str line)]
                         [(get record "form") (get record "response")]))
                     lines))))
      (finally (.delete (java.io.File. file))))))

;; ---- elsewhere ----------------------------------------------------------------------------

(deftest elsewhere-is-not-found
  (let [{:keys [handler]} (system "")]
    (is (= 404 (:status (request handler :get "/nope"))))
    (is (= 404 (:status (request handler :get "/submit"))))
    (is (= 404 (:status (request handler :delete "/"))))))

(deftest the-state-starts-as-given
  (is (= {:markdown "# Hi\n" :revision 0 :count 0 :submissions {} :responses []}
         @(server/new-state "# Hi\n"))))

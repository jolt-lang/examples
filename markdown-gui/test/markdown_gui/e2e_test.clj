(ns markdown-gui.e2e-test
  "The whole loop over real HTTP: the server, the datastar client drawing the
  page it streams, what the user types sent back on submit."
  (:require [clojure.test :refer [deftest is testing]]
            [jolt.datastar.client :as ds]
            [markdown-gui.client :as client]
            [markdown-gui.server :as server]
            [markdown-gui.test-backend :as tb]))

(def ^:private profile-md
  (str "# Profile\n\nTell us.\n\n<form id=\"profile\">\n"
       "<input bind=\"name\" label=\"Name\" />\n<checkbox bind=\"ok\">Agree</checkbox>\n"
       "<button submit>Send</button>\n</form>\n"))

(defn- wait-for
  "Whether `pred` held within a few seconds."
  [pred]
  (loop [i 0]
    (cond
      (pred) true
      (> i 240) false
      :else (do (Thread/sleep 25) (recur (inc i))))))

(defn- open
  "A server on a free port and a client drawing its page in memory. Has `:root`
  (what is drawn), `:client`, `:logged` (the submissions), `:errors`, `:post!`
  (a document to the server) and `:stop!`."
  [markdown]
  (let [logged (atom [])
        errors (atom [])
        {:keys [port handler stop!]} (server/start! {:port 0 :markdown markdown :on-submit #(swap! logged conj %)})
        c (client/make {:url (str "http://127.0.0.1:" port "/")
                        :backend :generic
                        :root [:vbox {:id "app"} [:label {:label "connecting…"}]]
                        :on-ui (fn [f] (f))
                        :on-error (fn [e _] (swap! errors conj (ex-message e)))})
        root (tb/mount (client/view c))]
    {:root root :client c :logged logged :errors errors
     :post! (fn [markdown] (handler {:request-method :post :uri "/"
                                     :body (java.io.ByteArrayInputStream. (.getBytes markdown "UTF-8"))}))
     :stop! stop!}))

(defn- type-into!
  "What the toolkit does when the user leaves `entry` having typed `text`."
  [root id text]
  ((:on-change (:props @(tb/by-id root id))) text))

(defn- press!
  "What the toolkit does when the user clicks the button `id`."
  [root id]
  ((:on-click (:props @(tb/by-id root id)))))

(defn- label-of
  "The `:label` the widget `id` is drawn with now."
  [root id]
  (some-> (tb/by-id root id) deref :props :label))

(defn- prop-of
  "The `k` prop of the widget `id` now."
  [root id k]
  (some-> (tb/by-id root id) deref :props k))

(def ^:private interactive-md
  (str "# Counter\n\n"
       "<state count={1} />\n<let double={count * 2} />\n\n"
       "<card title=\"Counter\">\n"
       "<row>\n<button onpress={set(count, count + 1)}>+1</button>\n<button onpress={set(count, 1)}>reset</button>\n</row>\n\n"
       "Count: {count}, double: {double}\n\n"
       "{#if count > 2}\nBig\n{:else}\nSmall\n{/if}\n"
       "</card>\n\n"
       "<form id=\"order\">\n"
       "<input type=\"number\" bind=\"qty\" min=0 max=5 value=2 />\n"
       "<radio-group bind=\"size\" label=\"Size\" value=\"s\">\n<radio value=\"s\">Small</radio>\n<radio value=\"l\">Large</radio>\n</radio-group>\n"
       "<slider bind=\"heat\" min=0 max=10 value=5 label=\"Heat\" />\n"
       "<switch bind=\"gift\" label=\"Gift wrap\" />\n"
       "<button submit>Order</button>\n"
       "</form>\n"))

(deftest the-page-is-interactive
  (let [{:keys [root client logged errors stop!]} (open interactive-md)]
    (try
      (client/connect! client)
      (is (wait-for #(some? (tb/by-id root "field-qty-less"))))
      (testing "values are drawn from their signals"
        (is (= "1" (label-of root "p-count-count-double-double-v")))
        (is (= "2" (label-of root "p-count-count-double-double-v-2")) "a computed value"))
      (testing "a button's expression changes the state and what reads it redraws"
        (press! root "button-1")
        (is (= "2" (label-of root "p-count-count-double-double-v")))
        (is (= "4" (label-of root "p-count-count-double-double-v-2")))
        (is (some? (tb/by-id root "p-small")) "the else branch, count not over 2 yet"))
      (testing "a condition picks its branch"
        (press! root "button-1")                       ; count 3
        (is (some? (tb/by-id root "p-big")))
        (is (nil? (tb/by-id root "p-small")))
        (press! root "button-reset")
        (is (= "1" (label-of root "p-count-count-double-double-v")))
        (is (some? (tb/by-id root "p-small")))
        (is (nil? (tb/by-id root "p-big"))))
      (testing "a radio group moves its choice"
        (is (true? (prop-of root "option-size-s" :active)))
        ((:on-toggled (:props @(tb/by-id root "option-size-l"))))
        (is (= "l" (:size (ds/signals client))))
        (is (true? (prop-of root "option-size-l" :active)))
        (is (false? (prop-of root "option-size-s" :active))))
      (testing "a slider steps within its range"
        (is (= "5" (label-of root "field-heat-value")))
        (press! root "field-heat-more")
        (is (= "6" (label-of root "field-heat-value")))
        (dotimes [_ 6] (press! root "field-heat-more"))
        (is (= 10 (:heat (ds/signals client))) "clamped at max"))
      (testing "a number input steps within its range"
        (press! root "field-qty-more")
        (is (= 3 (:qty (ds/signals client)))))
      (testing "a switch toggles its signal"
        ((:on-toggled (:props @(tb/by-id root "field-gift"))))
        (is (true? (:gift (ds/signals client)))))
      (testing "submit posts the form's values, and the server keeps them as structured data"
        (press! root "button-order")
        (is (wait-for #(seq @logged)))
        (is (= [{:form "order"
                 :response {"qty" 3 "size" "l" "heat" 10 "gift" true}}]
               (mapv #(select-keys % [:form :response]) @logged))
            "only this form's fields, under the names the document gave them"))
      (is (empty? @errors) (str @errors))
      (finally (stop!)))))

(deftest a-form-is-drawn-filled-in-and-submitted
  (let [{:keys [root client logged errors post! stop!]} (open profile-md)]
    (try
      (client/connect! client)
      (testing "the page arrives"
        (is (wait-for #(some? (tb/by-id root "field-name-input"))))
        (is (some? (tb/by-id root "h-profile")))
        (is (not (some #(= "connecting…" %) (tb/labels root))) "in place of what was drawn first"))
      (testing "what the user types is the form's signal"
        (type-into! root "field-name-input" "Ada")
        ((:on-toggled (:props @(tb/by-id root "field-ok"))))
        (is (= "Ada" (:name (ds/signals client))))
        (is (true? (:ok (ds/signals client)))))
      (testing "and is sent on submit"
        (press! root "button-send")
        (is (wait-for #(seq @logged)))
        (is (= [["profile" {"name" "Ada" "ok" true}]]
               (mapv (juxt :form :response) @logged)))
        (is (wait-for #(re-matches #"Submitted once, at \d\d:\d\d:\d\d"
                                   (some-> (tb/by-id root "form-profile-status") deref :props :label)))))
      (testing "a document posted later redraws the page"
        (post! "# Later\n\nBye.\n")
        (is (wait-for #(some? (tb/by-id root "h-later"))))
        (is (nil? (tb/by-id root "form-profile-status")) "the form is gone"))
      (is (empty? @errors) (str @errors))
      (finally (stop!)))))

(deftest a-form-keeps-what-was-typed-when-the-document-is-posted-again
  (let [{:keys [root client logged post! stop!]} (open profile-md)]
    (try
      (client/connect! client)
      (is (wait-for #(some? (tb/by-id root "field-name-input"))))
      (type-into! root "field-name-input" "Grace")
      (post! (str profile-md "\nOne more line.\n"))
      (is (wait-for #(some? (tb/by-id root "p-one-more-line"))))
      (is (= "Grace" (:name (ds/signals client))))
      (is (= "Grace" (:text (:props @(tb/by-id root "field-name-input")))))
      (finally (stop!)))))

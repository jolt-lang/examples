(ns markdown-gui.widgets-test
  "The widgets: a form and its fields, drawn so that the client keeps what the
  user types in signals and the submit button posts them."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [markdown-gui.render :as r]))

(defn- children [el] (rest (if (map? (second el)) (rest el) el)))
(defn- props [el] (or (second el) {}))
(defn- child
  ([el] (child el 0))
  ([el n] (nth (children el) n)))

(defn- generic [md opts] (r/render md (merge {:backend :generic} opts)))

(defn- body-of
  "The body of the one form on a page."
  [md opts]
  (child (child (generic md opts))))

(defn- field-of
  "The `n`-th field (0 by default) of a page with one form."
  ([md] (field-of md {} 0))
  ([md opts] (field-of md opts 0))
  ([md opts n] (child (body-of md opts) n)))

(def form-md
  "<form id=\"profile\">\n<input bind=\"name\" label=\"Name\" placeholder=\"Your name\" />\n<checkbox bind=\"ok\">Agree</checkbox>\n<button submit>Send</button>\n</form>\n")

;; ---- the form ----------------------------------------------------------------------

(deftest a-form-is-a-frame-around-its-fields
  (let [form (child (generic form-md {}))
        body (child form)
        [name-row ok send] (children body)]
    (is (= :frame (first form)))
    (is (= {:id "form-profile"} (props form)))
    (is (= "form-profile-body" (:id (props body))))
    (is (not (contains? (props body) :data-signals-if-missing)) "no initial values, no signals")
    (is (= [:hbox {:id "field-name" :spacing 2}
            [:label {:id "field-name-label" :label "Name" :valign :center}]
            [:entry {:id "field-name-input" :data-bind :name :placeholder "Your name" :hexpand true}]]
           name-row))
    (is (= [:checkbutton {:id "field-ok" :label "Agree" :data-bind :ok}] ok))
    (is (= [:button {:id "button-send" :label "Send" :halign :start
                     :data-indicator :_busy
                     :data-attr {:sensitive "(not $_busy)"}
                     :data-on {:click "(POST \"/submit?form=profile\" {:include \"^(name|ok)$\"})"}}]
           send))))

(deftest a-form-is-titled-by-its-title
  (is (= {:id "form-feedback" :label "Feedback"}
         (props (child (generic "<form title=\"Feedback\">\n<button submit>Send</button>\n</form>\n" {}))))))

(deftest a-form-without-an-id-is-named-by-its-first-field
  (is (= "form-name" (:id (props (child (generic "<form>\n<input bind=\"name\" />\n</form>\n" {})))))))

(deftest initial-values-are-signals-that-are-only-set-once
  (let [md (str "<form id=\"f\">\n"
                "<input bind=\"name\" value=\"Ada\" />\n"
                "<checkbox bind=\"ok\" checked />\n"
                "<radio-group bind=\"size\" value=\"s\"><radio value=\"s\">S</radio></radio-group>\n"
                "</form>\n")]
    (is (= {:name "Ada" :ok true :size "s"}
           (:data-signals-if-missing (props (body-of md {})))))))

(deftest a-status-line-is-drawn-last-when-the-server-has-one
  (let [fields (vec (children (body-of form-md {:status {"profile" "Submitted 2 times"}})))]
    (is (= [:label {:id "form-profile-status" :label "Submitted 2 times"}] (peek fields)))
    (testing "and not without one"
      (is (= 3 (count (children (body-of form-md {}))))))))

;; ---- fields -------------------------------------------------------------------------

(deftest an-input-without-a-label-is-just-its-entry
  (is (= [:hbox {:id "field-name" :spacing 2}
          [:entry {:id "field-name-input" :data-bind :name :hexpand true}]]
         (field-of "<form>\n<input bind=\"name\" />\n</form>\n"))))

(deftest a-textarea-is-an-entry-too
  (is (= :entry (first (child (field-of "<form>\n<textarea bind=\"bio\" />\n</form>\n"))))))

(deftest a-checkbox-with-a-value-is-one-option-of-a-set
  (is (= [:checkbutton {:id "field-langs-el" :label "Greek" :data-bind :langs.el}]
         (field-of "<form>\n<checkbox bind=\"langs\" value=\"el\">Greek</checkbox>\n</form>\n")))
  (is (= {:langs {:el true}}
         (:data-signals-if-missing
          (props (body-of "<form>\n<checkbox bind=\"langs\" value=\"el\" checked>Greek</checkbox>\n</form>\n" {}))))))

(deftest a-switch-is-a-checkbox
  (is (= [:checkbutton {:id "field-gift" :label "Gift wrap" :data-bind :gift}]
         (field-of "<form>\n<switch bind=\"gift\" label=\"Gift wrap\" />\n</form>\n"))))

(deftest a-radio-group-is-one-checkbox-per-option
  (let [group (field-of "<form>\n<radio-group bind=\"size\" label=\"Size\">\n<radio value=\"s\">Small</radio>\n<radio value=\"l\">Large</radio>\n</radio-group>\n</form>\n")
        [_ s l] (children group)]
    (is (= [:vbox {:id "field-size" :spacing 0}] (subvec group 0 2)))
    (is (= [:label {:id "field-size-label" :label "Size"}] (child group)))
    (is (= [:checkbutton {:id "option-size-s" :label "Small"
                          :data-attr {:active "(= $size \"s\")"}
                          :data-on {:toggled "(set! $size \"s\")"}}]
           s))
    (is (= "option-size-l" (:id (props l))))))

(deftest a-select-is-a-radio-group-of-its-options
  (let [group (field-of "<form>\n<select bind=\"flavour\" label=\"Flavour\">\n<option value=\"mint\">Mint</option>\n</select>\n</form>\n")]
    (is (= "field-flavour" (:id (props group))))
    (is (= "option-flavour-mint" (:id (props (child group 1)))))))

(deftest a-slider-is-a-stepper-within-its-range
  (let [group (field-of "<form>\n<slider bind=\"heat\" min=0 max=10 label=\"Heat\" />\n</form>\n")
        [_ less value more] (children group)]
    (is (= "field-heat" (:id (props group))))
    (is (= [:button {:id "field-heat-less" :label "−" :data-on {:click "(set! $heat (max 0 (dec (or $heat 0))))"}}] less))
    (is (= [:label {:id "field-heat-value" :data-text "(str $heat)" :width-request 4}] value))
    (is (= [:button {:id "field-heat-more" :label "+" :data-on {:click "(set! $heat (min 10 (inc (or $heat 0))))"}}] more))
    (is (= {:heat 0} (:data-signals-if-missing (props (body-of "<form>\n<slider bind=\"heat\" min=0 max=10 />\n</form>\n" {})))))))

(deftest a-number-input-is-a-stepper
  (is (= "field-qty-less" (:id (props (child (field-of "<form>\n<input type=\"number\" bind=\"qty\" min=1 max=5 value=3 />\n</form>\n"))))))
  (is (= {:qty 3} (:data-signals-if-missing (props (body-of "<form>\n<input type=\"number\" bind=\"qty\" value=3 />\n</form>\n" {}))))))

;; ---- buttons --------------------------------------------------------------------------

(deftest a-submit-button-outside-a-form-posts-everything
  (is (= {:data-on {:click "(POST \"/submit\")"}}
         (select-keys (props (child (generic "<button submit>Send</button>\n" {}))) [:data-on]))))

(deftest a-submit-button-posts-where-the-form-says
  (is (re-find #"\(POST \"/feedback\?form="
               (-> (body-of "<form action=\"/feedback\">\n<button submit>Send</button>\n</form>\n" {})
                   children vec peek props :data-on :click))))

(deftest each-form-posts-its-own-fields
  (let [md "<form id=\"a\">\n<input bind=\"x\" />\n<button submit>Send</button>\n</form>\n\n<form id=\"b\">\n<input bind=\"langs.el\" />\n<input bind=\"y\" />\n<button submit>Send</button>\n</form>\n"
        [a b] (children (generic md {}))
        send-of (fn [form] (peek (vec (children (child form)))))
        a-send (send-of a)
        b-send (send-of b)]
    (is (= "(POST \"/submit?form=a\" {:include \"^(x)$\"})" (-> a-send props :data-on :click)))
    (is (= "(POST \"/submit?form=b\" {:include \"^(langs\\\\.el|y)$\"})" (-> b-send props :data-on :click)))
    (is (= "button-send-2" (:id (props b-send))))))

(deftest a-button-is-named-by-its-label-attribute
  (is (= "Go" (:label (props (child (generic "<button label=\"Go\">ignored</button>\n" {})))))))

;; ---- layout -----------------------------------------------------------------------------

(deftest layout-widgets-are-boxes-and-frames
  (let [page (generic "<card title=\"Order\">\n<row>\n<button>A</button><button>B</button>\n</row>\n</card>\n\n<column>\n<divider />\n</column>\n" {})]
    (is (= [:frame {:id "card-order" :label "Order"}
            [:vbox {:id "card-order-body" :spacing 4}
             [:hbox {:id "row" :spacing 2}
              [:button {:id "button-a" :label "A" :halign :start}]
              [:button {:id "button-b" :label "B" :halign :start}]]]]
           (child page)))
    (is (= [:vbox {:id "column" :spacing 4} [:separator {:id "divider"}]] (child page 1)))))

;; ---- what a document gets wrong ---------------------------------------------------------

(deftest a-field-without-a-bind-is-said-rather-than-bound
  (let [{:keys [page warnings]} (r/analyze "<form>\n<input label=\"Name\" />\n</form>\n" {:backend :generic})
        [label entry] (children (child (child (child page))))]
    (is (= "Name" (:label (props label))))
    (is (= :entry (first entry)))
    (is (nil? (:data-bind (props entry))))
    (is (= 1 (count warnings)))
    (is (re-find #"<input> needs bind" (first warnings)))))

(deftest a-button-with-nothing-to-do-is-still-a-button
  (is (= [:button {:id "button-wait" :label "wait" :halign :start}] (child (generic "<button>wait</button>\n" {})))))

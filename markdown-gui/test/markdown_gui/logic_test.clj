(ns markdown-gui.logic-test
  "What a document works out on the client: values, state, conditions and the
  actions a press runs, each as the expression the datastar client evaluates."
  (:require [clojure.test :refer [deftest is testing]]
            [markdown-gui.render :as r]))

(defn- children [el] (rest (if (map? (second el)) (rest el) el)))
(defn- props [el] (or (second el) {}))
(defn- child
  ([el] (child el 0))
  ([el n] (nth (children el) n)))

(defn- generic [md opts] (r/render md (merge {:backend :generic} opts)))

(defn- text [el]
  (if (vector? el)
    (concat (when (and (= :label (first el)) (contains? (props el) :label)) [(:label (props el))])
            (mapcat text (children el)))
    (list)))

;; ---- values -------------------------------------------------------------------------

(deftest a-value-is-drawn-from-its-signal
  (testing "inside a component, where a brace is a value"
    (let [p (child (child (child (generic "<card>Total: {total}</card>\n" {}))))]
    (is (= :hbox (first p)))
    (is (= [:label {:id "p-total-total-s" :label "Total: "}] (child p)))
      (is (= [:label {:id "p-total-total-v" :data-text "(str $total)"}] (child p 1))))))

(deftest a-brace-outside-a-component-is-a-character
  (is (= ["Total: {total}"] (text (generic "Total: {total}\n" {})))))

(deftest two-values-are-two-labels
  (let [p (child (child (generic "<row>{a} and {b}</row>\n" {})))]
    (is (= ["(str $a)" "(str $b)"] (keep #(-> % props :data-text) (children p))))))

(deftest a-value-that-cannot-be-read-is-said
  (let [{:keys [page warnings]} (r/analyze "<card>Count: {count +}</card>\n" {:backend :generic})]
    (is (= ["Count: {count +}"] (text page)))
    (is (= 1 (count warnings)))
    (is (re-find #"count \+" (first warnings)))))

;; ---- state ----------------------------------------------------------------------------

(deftest state-and-let-belong-to-their-container
  (let [page (generic "<state count={1} step={2} name=\"Ann\" ok />\n<let total={count * step} />\n\nTotal: {total}\n" {})]
    (is (= {:data-signals-if-missing {:count 1 :step 2 :name "Ann" :ok true}
            :data-computed {:total "(* (or $count 0) (or $step 0))"}}
           (select-keys (props page) [:data-signals-if-missing :data-computed])))
    (is (= 1 (count (children page))) "the declarations draw nothing")))

(deftest declarations-inside-a-card-belong-to-it
  (let [body (child (child (generic "<card title=\"T\">\n<state n={1} />\n<let m={n + 1} />\ntext\n</card>\n" {})))]
    (is (= {:data-signals-if-missing {:n 1} :data-computed {:m "(+ (or $n 0) 1)"}}
           (select-keys (props body) [:data-signals-if-missing :data-computed])))
    (is (= ["text"] (text body)))))

(deftest a-state-that-is-not-a-value-is-said
  (let [{:keys [page warnings]} (r/analyze "<state n={x + 1} />\n" {})]
    (is (nil? (:data-signals-if-missing (props page))))
    (is (= 1 (count warnings)))
    (is (re-find #"<state> n" (first warnings)))))

;; ---- conditions -----------------------------------------------------------------------

(deftest an-if-draws-both-branches-and-shows-one
  (let [[block] (children (generic "{#if count > 3}\nbig\n{:else}\nsmall\n{/if}\n" {}))
        [then else] (children block)]
    (is (= "if-count-3" (:id (props block))))
    (is (= [:vbox {:id "if-count-3-then" :data-show "(> (or $count 0) 3)"} [:label {:id "p-big" :label "big"}]] then))
    (is (= [:vbox {:id "if-count-3-else" :data-show "(not (> (or $count 0) 3))"} [:label {:id "p-small" :label "small"}]] else))))

(deftest an-if-without-an-else-has-one-branch
  (is (= 1 (count (children (child (generic "{#if ok}\nyes\n{/if}\n" {})))))))

(deftest an-if-that-cannot-be-read-draws-its-first-branch
  (let [{:keys [page warnings]} (r/analyze "{#if x & y}\nyes\n{:else}\nno\n{/if}\n" {})]
    (is (= ["yes"] (text page)))
    (is (= 1 (count warnings)))))

(deftest each-is-not-drawn-but-is-said
  (let [{:keys [page warnings]} (r/analyze "{#each xs as x}\n- {x}\n{/each}\n" {})]
    (is (= [] (text page)))
    (is (re-find #"\{#each\}" (first warnings)))))

;; ---- actions --------------------------------------------------------------------------

(deftest a-button-presses-with-an-expression
  (is (= {:data-on {:click "(set! $count (+ (or $count 0) 1))"}}
         (select-keys (props (child (generic "<button onpress={set(count, count + 1)}>+1</button>\n" {}))) [:data-on]))))

(deftest a-press-that-cannot-be-read-is-said
  (let [{:keys [page warnings]} (r/analyze "<button onpress={launch()}>go</button>\n" {})]
    (is (= [:button {:id "button-go" :label "go" :halign :start}] (child page)))
    (is (re-find #"unknown function launch" (first warnings)))))

(deftest a-form-sends-where-its-onsubmit-says
  (let [send (peek (vec (children (child (child (generic "<form onsubmit={send(\"Profile\", { name, age })}>\n<input bind=\"name\" />\n<input bind=\"age\" />\n<button submit>Send</button>\n</form>\n" {}))))))]
    (is (= {:data-on {:click "(POST \"/submit?form=profile\" {:include \"^(name|age)$\"})"}}
           (select-keys (props send) [:data-on])))))

(deftest a-press-can-send
  (is (= {:data-on {:click "(POST \"/submit?form=profile\" {:include \"^(name)$\"})"}}
         (select-keys (props (child (generic "<button onpress={send(\"Profile\", { name })}>Go</button>\n" {}))) [:data-on]))))

;; ---- showing a value -------------------------------------------------------------------

(deftest a-metric-shows-a-label-and-its-value
  (let [[label value] (children (child (generic "<metric label=\"Big\" value={count} />\n" {})))]
    (is (= "Big" (:label (props label))))
    (is (= {:data-text "(str $count)"} (select-keys (props value) [:data-text])))))

(deftest a-badge-is-bold-and-coloured-on-gtk
  (is (= [:span "Status " [:span {:weight "bold" :foreground "#16a34a"} "online"]]
         (:markup (props (child (r/render "Status <badge color=green>online</badge>\n" {:backend :gtk})))))))

(deftest a-coloured-word-is-coloured-on-gtk
  (is (= [:span [:span {:foreground "#2563eb"} "blue"] " word"]
         (:markup (props (child (r/render "[blue]{.blue} word\n" {:backend :gtk})))))))

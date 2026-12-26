(ns markdown-gui.render-test
  (:require [clojure.test :refer [deftest is testing]]
            [markdown-gui.render :as r]))

;; ---- helpers to read a rendered page -----------------------------------------

(defn- children
  "The children of element `el`, in order (its props map left out)."
  [el]
  (rest (if (map? (second el)) (rest el) el)))

(defn- props [el] (or (second el) {}))

(defn- child
  "The `n`-th child of a page (0 by default)."
  ([page] (child page 0))
  ([page n] (nth (children page) n)))

(defn- id? [el] (boolean (:id (props el))))

(defn- text
  "What a page says: the labels of its plain labels, in order."
  [el]
  (if (vector? el)
    (concat (when (and (= :label (first el)) (contains? (props el) :label))
              [(:label (props el))])
            (mapcat text (children el)))
    (list)))

(defn- all-ids [el]
  (if (vector? el)
    (concat (when (:id (props el)) [(:id (props el))])
            (mapcat all-ids (filter vector? (children el))))
    (list)))

(defn- markers
  "The marker labels of a list `el`'s item rows."
  [el]
  (map (comp :label props #(first (children %))) (children el)))

(defn- generic [md] (r/render md {:backend :generic}))

;; ---- the page ------------------------------------------------------------------

(deftest the-page-is-one-root-with-an-id
  (let [page (generic "# Title\n\nText.\n")]
    (is (= :vbox (first page)))
    (is (= "app" (:id (second page))))
    (is (= [[:label {:id "h-title" :label "Title"}]
            [:label {:id "p-text" :label "Text."}]]
           (vec (children page))))))

(deftest spacing-is-in-each-backend-s-units
  (testing "GTK lays out in pixels"
    (is (< 1 (:spacing (second (r/render "x" {:backend :gtk}))))))
  (testing "the terminal counts cells"
    (is (= {:id "app" :margin 1 :spacing 1}
           (select-keys (second (r/render "x" {:backend :tui})) [:id :margin :spacing])))))

;; ---- inline content -------------------------------------------------------------

(deftest inline-marks-merge-into-one-text
  (is (= [[:label {:id "p-hello-bold-world" :label "Hello bold world."}]]
         (vec (children (generic "Hello **bold** *world*.\n"))))))

(deftest a-soft-break-reads-as-a-space
  (is (= ["one two"] (text (generic "one\ntwo\n")))))

(deftest gtk-draws-inline-marks-as-pango-markup
  (let [p (child (r/render "a **b** *c* `d` ~~e~~ [f](https://example.com)\n" {:backend :gtk}))]
    (is (= [:span
            "a "
            [:span {:weight "bold"} "b"]
            " "
            [:span {:style "italic"} "c"]
            " "
            [:span {:font_family "monospace"} "d"]
            " "
            [:span {:strikethrough true} "e"]
            " "
            [:a {:href "https://example.com"} "f"]]
           (:markup (props p))))
    (is (true? (:wrap (props p))))
    (testing "xalign is a float, as the toolkit's takes"
      (is (double? (:xalign (props p))))
      (is (double? (:xalign (props (child (child (r/render "```sh\nls\n```\n" {:backend :gtk}))))))))))

(deftest gtk-plain-text-is-one-span
  (is (= [:span "plain"] (:markup (props (child (r/render "plain\n" {:backend :gtk})))))))

(deftest tui-wraps-text-and-keeps-code-marks
  (let [p (props (child (r/render "run `ls` *now*\n" {:backend :tui})))]
    (is (= "run `ls` now" (:label p)))
    (is (nil? (:bold p))))
  (is (= "aaa bbb\nccc" (:label (props (child (r/render "aaa bbb ccc\n" {:backend :tui :width 7})))))))

(deftest a-link-keeps-its-address-where-it-cannot-be-followed
  (is (= ["f (https://example.com)"] (text (generic "[f](https://example.com)\n")))))

(deftest an-image-reads-as-its-alt-text
  (is (= ["[image: logo https://example.com/a.png]"]
         (text (generic "![logo](https://example.com/a.png)\n")))))

;; ---- blocks ----------------------------------------------------------------------

(deftest headings-are-plain-labels-without-a-backend
  (is (= [[:label {:id "h-one" :label "One"}] [:label {:id "h-two" :label "Two"}]]
         (vec (children (generic "# One\n\n## Two\n"))))))

(deftest gtk-headings-grow-with-the-level
  (let [[h1 h3] (children (r/render "# One\n\n### Three\n" {:backend :gtk}))]
    (is (= [:span {:weight "bold" :size "xx-large"} "One"] (:markup (props h1))))
    (is (= [:span {:weight "bold" :size "large"} "Three"] (:markup (props h3))))))

(deftest tui-headings-are-bold
  (is (true? (:bold (props (child (r/render "# One\n" {:backend :tui})))))))

(deftest a-rule-is-a-separator
  (is (= [[:separator {:id "hr"}] [:separator {:id "hr-2"}]]
         (vec (children (generic "---\n\n***\n"))))))

(deftest a-code-block-keeps-its-lines-and-language
  (let [md "```clj\n(+ 1 2)\n(- 3 4)\n```\n"
        frame (child (generic md))
        code (child frame)]
    (is (= :frame (first frame)))
    (is (= "clj" (:label (props frame))))
    (is (= "(+ 1 2)\n(- 3 4)" (:label (props code))))
    (is (= [:span {:font_family "monospace"} "(+ 1 2)\n(- 3 4)"]
           (:markup (props (child (child (r/render md {:backend :gtk})))))))))

(deftest a-list-lays-out-markers-beside-items
  (let [[ul ol] (children (generic "- one\n- two\n\n  nested\n\n1. first\n2. second\n"))]
    (is (= :vbox (first ul)))
    (is (= ["•" "•"] (markers ul)))
    (is (= ["one"] (text (second (children (first (children ul)))))))
    (is (= ["two" "nested"] (text (second (children (second (children ul)))))))
    (is (= ["1." "2."] (markers ol)))
    (is (= ["1." "first" "2." "second"] (text ol)))))

(deftest a-tight-list-has-no-gaps-between-items
  (is (zero? (:spacing (props (child (generic "- one\n- two\n"))))))
  (is (pos? (:spacing (props (child (generic "- one\n\n- two\n")))))))

(deftest task-items-are-marked
  (let [marks (fn [opts] (markers (child (r/render "- [ ] todo\n- [x] done\n" opts))))]
    (is (= ["o" "x"] (marks {:backend :generic})))
    (is (= ["☐" "☑"] (marks {:backend :gtk})))
    (is (= ["[ ]" "[x]"] (marks {:backend :tui})))))

(deftest a-table-is-a-grid-of-fixed-width-labels
  (let [md "| a | bb |\n|---|---|\n| 1 | 222 |\n"
        table (child (generic md))
        rows (filter #(= :hbox (first %)) (children table))]
    (is (= 2 (count rows)))
    (is (= [["a" "bb"] ["1" "222"]] (mapv #(mapv (comp :label props) (children %)) rows)))
    (testing "every column is as wide as its widest cell, with room to spare"
      (is (= [[3 5] [3 5]] (mapv #(mapv (comp :width-request props) (children %)) rows))))
    (testing "the header is bold and parted from the body by a rule"
      (is (= {:bold true} (select-keys (props (first (children (first (filter #(= :hbox (first %))
                                                                              (children (child (r/render md {:backend :tui}))))))))
                                     [:bold])))
      (is (= :separator (first (child table 1)))))))

(deftest a-callout-is-a-framed-titled-note
  (let [callout (child (generic "> [!WARNING] Downtime\n> The table is locked.\n"))]
    (is (= :frame (first callout)))
    (is (= "warning-downtime" (:id (props callout))))
    (is (= "WARNING · Downtime" (:label (props callout))))
    (is (= ["The table is locked."] (text callout)))))

(deftest a-plain-quote-is-an-untitled-frame
  (let [quote (child (generic "> said\n"))]
    (is (nil? (:label (props quote))))
    (is (= ["said"] (text quote)))))

;; ---- ids ---------------------------------------------------------------------------

(deftest ids-are-unique-and-stable
  (let [md "# T\n\nsame\n\nsame\n\nother\n"
        ids (all-ids (generic md))]
    (is (= ids (distinct ids)) "no id twice in a document")
    (is (= ids (all-ids (generic md))) "the same text gives the same ids")
    (is (= ["app" "h-t" "p-same" "p-same-2" "p-other"] ids))
    (testing "an edit moves only the id of the text that changed"
      (is (= ["app" "h-t" "p-same" "p-same-2" "p-edited"]
             (all-ids (generic "# T\n\nsame\n\nsame\n\nedited\n")))))))

(deftest every-block-has-an-id
  (let [page (generic "> q\n\n```sh\nls\n```\n\n- i\n\n| a |\n|---|\n| b |\n\n---\n")]
    (is (every? id? (concat (children page) (mapcat children (children page)))))))

;; ---- analysing a document -----------------------------------------------------------

(deftest analyze-reports-the-title
  (is (= "Profile" (:title (r/analyze "# Profile\n\nx" {}))))
  (is (nil? (:title (r/analyze "no heading" {})))))

(deftest any-text-is-a-page
  (is (= :vbox (first (generic ""))))
  (is (= :vbox (first (generic "<form><input><checkbox></form> not closed")))))
